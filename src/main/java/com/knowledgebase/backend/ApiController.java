package com.knowledgebase.backend;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 知识库 HTTP 入口：处理登录、文件传输和业务路由，统一封装接口响应。
 */
@RestController
public class ApiController {
    private final AuthService auth;
    private final BusinessStore store;
    private final BusinessService business;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    /**
     * 注入认证、事务存储、业务规则、数据库访问器及 JSON 解析器。
     */
    public ApiController(AuthService auth, BusinessStore store, BusinessService business, JdbcTemplate jdbc, ObjectMapper json) {
        this.auth = auth;
        this.store = store;
        this.business = business;
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * 把业务结果封装为统一的成功响应。
     */
    private Map<String, Object> success(Object data) { return Jsons.map("code", 0, "data", data, "message", "操作成功"); }

    /**
     * 执行数据库探针，确认服务与数据库连接均可用。
     */
    @GetMapping("/health")
    public Map<String, Object> health() {
        jdbc.queryForObject("SELECT 1", Integer.class);
        return success(Jsons.map("status", "ok"));
    }

    /**
     * 解析登录请求并校验用户名和密码。
     */
    @PostMapping("/api/auth/login")
    public Map<String, Object> login(HttpServletRequest request) throws IOException {
        Map<String, Object> body = readBody(request);
        if (!(body.get("username") instanceof String) || !(body.get("password") instanceof String))
            throw new ApiException(400, "请输入用户名和密码");
        return success(auth.login(Jsons.str(body, "username"), Jsons.str(body, "password")));
    }

    /**
     * 接收上传文件及文档元数据，鉴权后保存到数据库。
     */
    @PostMapping(value = "/api/knowledge/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> upload(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam("file") MultipartFile file, @RequestParam("type") String type,
            @RequestParam(value = "scene", defaultValue = "") String scene,
            @RequestParam("tags") List<String> tags) throws IOException {
        Map<String, Object> user = auth.authenticate(authorization);
        if (file.getOriginalFilename() == null) throw new ApiException(400, "请选择要上传的文件");
        return success(store.run(user, c -> business.upload(c, file.getOriginalFilename(),
                file.getContentType() == null ? "application/octet-stream" : file.getContentType(),
                bytes(file), type, scene, tags)));
    }

    /**
     * 读取上传文件字节；读取失败时返回业务错误。
     */
    private byte[] bytes(MultipartFile file) {
        try { return file.getBytes(); }
        catch (IOException error) { throw new ApiException(400, "无法读取上传文件"); }
    }

    /**
     * 鉴权后返回文件内容，并设置安全的下载响应头。
     */
    @PostMapping("/api/knowledge/documents/{id}/file/download")
    public ResponseEntity<byte[]> download(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @org.springframework.web.bind.annotation.PathVariable String id) {
        Map<String, Object> user = auth.authenticate(authorization);
        byte[] contents = store.run(user, c -> business.download(c, id));
        String filename = business.filename(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20"))
                .body(contents);
    }

    /**
     * 鉴权、解析业务路径，再把请求交给业务服务；AI 调用在写入事务之外执行。
     */
    @RequestMapping(value = "/api/knowledge/**", method = {RequestMethod.GET, RequestMethod.POST})
    public Map<String, Object> knowledge(HttpServletRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) throws IOException {
        Map<String, Object> user = auth.authenticate(authorization);
        String path = request.getRequestURI().substring("/api/knowledge/".length());
        String[] parts = java.util.Arrays.stream(path.split("/"))
                .map(part -> URLDecoder.decode(part, StandardCharsets.UTF_8)).toArray(String[]::new);
        Map<String, Object> body = request.getMethod().equals("POST") ? readBody(request) : Jsons.map();
        if (path.equals("units/filter-options") && request.getMethod().equals("GET")) return success(business.filterOptions());
        // 模型调用可能耗时：先在短事务中校验文档并取副本，调用完成后再开事务保存候选知识。
        if (request.getMethod().equals("POST") && parts.length == 3 && parts[0].equals("documents") && parts[2].equals("extractions") && business.aiConfigured()) {
            Map<String, Object> doc = store.run(user, c -> business.extractableDocument(c, parts[1]));
            List<Map<String, Object>> candidates = business.aiCandidates(doc, body, parts[1]);
            return success(store.run(user, c -> business.extraction(c, parts[1], body, candidates)));
        }
        return success(store.run(user, c -> dispatch(c, parts, body, request.getMethod())));
    }

    /**
     * 解析 JSON 请求体；空请求体返回空对象，无效 JSON 返回错误。
     */
    private Map<String, Object> readBody(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readAllBytes();
        if (bytes.length == 0) return Jsons.map();
        try { return json.readValue(bytes, new TypeReference<>() { }); }
        catch (Exception error) { throw new ApiException(400, "请求内容无效"); }
    }

    /**
     * 按请求方法和路径分派知识、文档、问答、分类、待办及运营接口。
     */
    private Object dispatch(BusinessStore.Context c, String[] p, Map<String, Object> body, String method) {
        String path = String.join("/", p);
        if (method.equals("GET")) return switch (path) {
            case "overview" -> business.overview(c);
            case "taxonomy" -> business.taxonomy(c);
            case "taxonomy/document-templates" -> business.templates(c);
            case "operations" -> {
                Map<String, Object> data = Jsons.object(business.operations(c));
                yield Jsons.map("kpis", data.get("kpis"), "taxonomy", data.get("taxonomy"), "home", data.get("home"));
            }
            default -> throw new ApiException(404, "接口不存在");
        };
        if (path.equals("libraries/list-page")) return business.overviewList(c, body);
        if (path.equals("questions/samples/list-page")) return business.samples("questions", body);
        if (path.equals("documents/sample-files/list-page")) return business.samples("sampleFiles", body);
        if (path.equals("factors/list-page")) return business.samples("factors", body);
        if (path.equals("units/list-page")) return business.listUnits(c, body);
        if (path.equals("units/add")) return business.addUnit(c, body);
        if (path.equals("documents/list-page")) return business.listDocuments(c, body);
        if (path.equals("documents/sync-published")) return business.syncPublished(c);
        if (path.equals("qa/ask")) return business.ask(c, Jsons.str(body, "question"));
        if (path.equals("qa/actions")) return business.qaAction(c, body);
        if (path.equals("taxonomy/actions")) return business.taxonomyAction(c, body);
        if (path.equals("todos/list-page")) return business.samplesFromTodos(c, body);
        if (path.equals("todos/expert-mention")) return business.expertMention(c, body);
        if (p.length == 3 && p[0].equals("units") && p[2].equals("detail")) return business.unitDetail(c, p[1]);
        if (p.length == 3 && p[0].equals("units") && p[2].equals("actions")) return business.unitAction(c, p[1], body);
        if (p.length == 3 && p[0].equals("documents") && p[2].equals("detail")) return business.documentDetail(c, p[1]);
        if (p.length == 3 && p[0].equals("documents") && p[2].equals("access-requests")) return business.requestDocumentAccess(c, p[1]);
        if (p.length == 3 && p[0].equals("documents") && p[2].equals("extractions")) return business.extraction(c, p[1], body, null);
        if (p.length == 3 && p[0].equals("documents") && p[2].equals("complete")) return business.completeExtraction(c, p[1]);
        if (p.length == 4 && p[0].equals("documents") && p[2].equals("candidates")) return business.reviewCandidate(c, p[1], p[3], body);
        if (p.length == 5 && p[0].equals("documents") && p[2].equals("access-requests") && p[4].equals("decision"))
            return business.decideDocumentAccess(c, p[1], p[3], body);
        if (p.length == 4 && p[0].equals("qa") && p[1].equals("supplements")) return business.supplement(c, p[2], p[3], body);
        if (p.length == 4 && p[0].equals("taxonomy") && p[1].equals("tags") && p[3].equals("decision"))
            return business.tagDecision(c, p[2], body);
        if (p.length == 3 && p[0].equals("access-requests") && p[2].equals("decision")) return business.accessDecision(c, p[1], body);
        if (p.length == 3 && p[0].equals("operations") && p[2].equals("list-page")) return business.operationList(c, p[1], body);
        if (p.length == 4 && p[0].equals("operations") && p[1].equals("tasks") && p[3].equals("run")) return business.runOperation(c, p[2]);
        throw new ApiException(404, "接口不存在");
    }
}
