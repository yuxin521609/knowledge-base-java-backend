package com.knowledgebase.backend;

import static com.knowledgebase.backend.Jsons.array;
import static com.knowledgebase.backend.Jsons.bool;
import static com.knowledgebase.backend.Jsons.copy;
import static com.knowledgebase.backend.Jsons.map;
import static com.knowledgebase.backend.Jsons.number;
import static com.knowledgebase.backend.Jsons.object;
import static com.knowledgebase.backend.Jsons.str;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 知识库业务规则，处理权限、审核、文档、问答和运营流程。
 */
@Service
public class BusinessService {
    private final JdbcTemplate jdbc;
    private final Map<String, Object> seed;
    private final AiExtraction ai;

    /**
     * 加载原型样例与抽取模板，业务状态从数据库读取。
     */
    public BusinessService(JdbcTemplate jdbc, AiExtraction ai) throws IOException {
        this.jdbc = jdbc;
        this.ai = ai;
        try (var stream = new ClassPathResource("seed-full.json").getInputStream()) {
            seed = Jsons.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * 生成业务日志使用的日期。
     */
    private String today() { return LocalDate.now().toString(); }
    /**
     * 生成带前缀的随机标识。
     */
    private String id(String prefix) { return prefix + UUID.randomUUID(); }
    /**
     * 取得当前用户的角色代码。
     */
    private String role(BusinessStore.Context c) { return c.role(); }
    /**
     * 确定当前用户所属知识库。
     */
    private String ownLib(BusinessStore.Context c) { return role(c).equals("hq") ? "通用库" : role(c).equals("ex") ? "" : str(c.user, "provinceName"); }
    /**
     * 取得当前用户所属地市。
     */
    private String ownCity(BusinessStore.Context c) { return str(c.user, "cityName"); }
    /**
     * 生成授权记录的申请方前缀。
     */
    private String accessPrefix(BusinessStore.Context c) { return Set.of("province", "city").contains(role(c)) ? str(c.user, "organizationCode") : role(c); }
    /**
     * 把申请方和资源标识拼成授权键。
     */
    private String accessKey(BusinessStore.Context c, String id) { return accessPrefix(c) + ":" + id; }
    /**
     * 判断资源与当前用户是否属于同一省份。
     */
    private boolean sameProvince(BusinessStore.Context c, Map<String, Object> item) {
        return !str(item, "provinceCode").isEmpty() && str(item, "provinceCode").equals(str(c.user, "provinceCode"));
    }
    /**
     * 判断资源与当前用户是否属于同一地市。
     */
    private boolean sameCity(BusinessStore.Context c, Map<String, Object> item) {
        return sameProvince(c, item) && !str(item, "cityCode").isEmpty() && str(item, "cityCode").equals(str(c.user, "cityCode"));
    }
    /**
     * 限制审核中知识的可见范围。
     */
    private boolean visible(BusinessStore.Context c, Map<String, Object> unit) {
        String stage = str(unit, "stage");
        // c0、c1 尚在地市或省级审核，后续阶段才向所有角色开放列表可见性。
        if (stage.equals("c0")) return !ownCity(c).isEmpty() && sameCity(c, unit);
        if (stage.equals("c1")) return sameCity(c, unit) || (ownCity(c).isEmpty() && sameProvince(c, unit));
        return true;
    }
    /**
     * 判断跨省资源是否需要授权。
     */
    private boolean locked(BusinessStore.Context c, Map<String, Object> item, String accessField) {
        if (Set.of("hq", "ex").contains(role(c)) || str(item, "lib").equals("通用库") || sameProvince(c, item)) return false;
        Object access = c.object(accessField).get(accessKey(c, str(item, "id")));
        return !"granted".equals(accessField.equals("access") ? str(object(access), "status") : str(access));
    }
    /**
     * 按标识查询知识单元，不存在时返回错误。
     */
    private Map<String, Object> unit(BusinessStore.Context c, String id) {
        return c.units.stream().filter(item -> str(item, "id").equals(id)).findFirst()
                .orElseThrow(() -> new ApiException(404, "知识单元不存在"));
    }
    /**
     * 从业务快照中查找文档元数据。
     */
    private Map<String, Object> document(BusinessStore.Context c, String id) {
        return array(c.state.get("documents")).stream().map(Jsons::object)
                .filter(item -> str(item, "id").equals(id)).findFirst()
                .orElseThrow(() -> new ApiException(404, "文档不存在"));
    }
    /**
     * 判断当前用户能否管理该文档。
     */
    private boolean manageDocument(BusinessStore.Context c, Map<String, Object> doc) {
        return sameProvince(c, doc) && (ownCity(c).isEmpty() || sameCity(c, doc));
    }
    /**
     * 识别仍待省级复核的专家认证结果。
     */
    private boolean pendingExpertReview(Map<String, Object> unit) {
        if (unit.containsKey("expertReviewPending")) return bool(unit.get("expertReviewPending"));
        List<Object> log = array(unit.get("log"));
        return str(unit, "id").startsWith("N") && str(unit, "stage").equals("p") && number(unit, "lv") == 2
                && !log.isEmpty() && str(array(log.getLast()).get(2)).equals("专家认证");
    }

    /**
     * 根据角色、地域和阶段计算可执行的知识操作。
     */
    private List<String> actions(BusinessStore.Context c, Map<String, Object> unit) {
        String key = accessKey(c, str(unit, "id"));
        // 前端按钮与服务端操作校验共用同一组动作，避免只隐藏按钮却允许直接调用接口。
        if (locked(c, unit, "access")) {
            return "pending".equals(str(object(c.object("access").get(key)), "status")) ? List.of() : List.of("request-access");
        }
        List<String> result = new ArrayList<>();
        String stage = str(unit, "stage");
        int level = number(unit, "lv");
        if (!ownCity(c).isEmpty() && sameCity(c, unit) && stage.equals("c0")) {
            if (!str(unit, "returnReason").isEmpty()) result.add("revise-return");
            else if (level == 0) result.addAll(List.of("confirm-city", "discard-city"));
            else result.add("submit-province");
        }
        if (ownCity(c).isEmpty() && !Set.of("hq", "ex").contains(role(c)) && sameProvince(c, unit)) {
            if (stage.equals("c1")) result.addAll(List.of("approve-province", "approve-province-expert", "reject-city"));
            if (stage.equals("p") && level == 0) result.addAll(List.of("recognize", "reject-draft"));
            if (stage.equals("p") && level == 1 && !str(unit, "returnReason").isEmpty()) result.add("revise-return");
            else if (stage.equals("p") && level == 1 && !c.array("expertQueue").contains(str(unit, "id"))) result.add("request-expert");
            if (stage.equals("p") && level == 2) {
                if (pendingExpertReview(unit)) result.addAll(List.of("accept-expert", "return-expert"));
                else result.add("verify");
            }
            if (stage.equals("p") && level == 3 && !str(unit, "type").equals("事实结论")) result.add("request-share");
        }
        if (role(c).equals("ex") && c.array("expertQueue").contains(str(unit, "id"))) result.addAll(List.of("certify", "reject-expert"));
        if (role(c).equals("hq") && stage.equals("s")) result.addAll(List.of("publish", "trial", "reject-share"));
        if (level >= 1 && !stage.equals("c0")) result.add("cite");
        return result;
    }

    /**
     * 生成知识视图；未授权时隐藏正文和流程日志。
     */
    private Map<String, Object> viewUnit(BusinessStore.Context c, Map<String, Object> item) {
        Map<String, Object> view = copy(item);
        boolean hidden = locked(c, item, "access");
        view.put("flowStatus", flowStatus(item));
        view.put("expertReviewPending", pendingExpertReview(item));
        if (hidden) {
            // 列表可展示标题等检索信息，但跨省未授权的正文、依据和流程日志不能返回。
            for (String field : List.of("content", "src", "scope", "by", "hit", "use")) view.put(field, "");
            for (String field : List.of("rule", "returnReason", "shareScope", "versions")) view.remove(field);
            view.put("log", List.of());
        }
        view.put("locked", hidden);
        view.put("accessStatus", str(object(c.object("access").get(accessKey(c, str(item, "id")))), "status").isEmpty()
                ? "none" : str(object(c.object("access").get(accessKey(c, str(item, "id")))), "status"));
        view.put("actions", actions(c, item));
        return view;
    }

    private String flowStatus(Map<String, Object> unit) {
        String stage = str(unit, "stage");
        int level = number(unit, "lv");
        boolean inProvince = Set.of("p", "s", "g").contains(stage);
        boolean headquartersOrigin = str(unit, "lib").equals("通用库") && str(unit, "origin").isEmpty();
        List<Map.Entry<String, Boolean>> steps = new ArrayList<>();
        if (!str(unit, "city").isEmpty()) {
            steps.add(Map.entry("地市录入", true));
            steps.add(Map.entry("地市确认", level >= 1 || !stage.equals("c0")));
            steps.add(Map.entry("省级审核", inProvince));
            steps.add(Map.entry("入省级库", inProvince));
        } else if (headquartersOrigin) {
            steps.add(Map.entry("总部录入", true));
            steps.add(Map.entry("总部认可", level >= 1));
        } else {
            steps.add(Map.entry("省级录入", true));
            steps.add(Map.entry("省级认可", level >= 1));
        }
        steps.add(Map.entry("专家认证", level >= 2));
        if (!headquartersOrigin) steps.add(Map.entry("省级认可专家认证", level >= 2 && !pendingExpertReview(unit)));
        steps.add(Map.entry("后验验证", level >= 3));
        if (!headquartersOrigin && !str(unit, "type").equals("事实结论")) {
            steps.add(Map.entry("申请共享", Set.of("s", "g").contains(stage)));
            steps.add(Map.entry("总部审核", stage.equals("g")));
            steps.add(Map.entry("入通用库", stage.equals("g")));
        }
        String last = steps.getLast().getKey();
        for (Map.Entry<String, Boolean> step : steps)
            if (!step.getValue()) return bool(unit.get("trial")) && step == steps.getLast() ? last + "（试用）" : step.getKey();
        return bool(unit.get("trial")) ? last + "（试用）" : last;
    }

    /**
     * 从数据库枚举表读取前端筛选项。
     */
    public Object filterOptions() {
        Map<String, Object> options = map("unitType", new ArrayList<>(), "libraryScope", new ArrayList<>(),
                "qualityLevel", new ArrayList<>(), "unitSource", new ArrayList<>(), "unitStage", new ArrayList<>());
        Map<String, String> names = Map.of("unit_type", "unitType", "library_scope", "libraryScope",
                "quality_level", "qualityLevel", "unit_source", "unitSource", "unit_stage", "unitStage");
        jdbc.query("SELECT category, code, label, stored_value FROM knowledge_enum_options ORDER BY category, sort_order", row -> {
            array(options.get(names.get(row.getString(1)))).add(map("code", row.getString(2), "label", row.getString(3), "storedValue", row.getString(4)));
        });
        return options;
    }

    /**
     * 校验枚举代码并取得对应存储值。
     */
    private String enumValue(String category, String code) {
        List<String> values = jdbc.query("SELECT stored_value FROM knowledge_enum_options WHERE category = ? AND code = ?",
                (row, index) -> row.getString(1), category, code);
        if (values.isEmpty()) throw new ApiException(400, "枚举值无效");
        return values.getFirst();
    }

    /** 列表默认每页 10 条，最多 50 条，与前端分页选项一致。 */
    private Map<String, Object> page(List<?> items, Map<String, Object> body) {
        int index;
        int size;
        try {
            index = body.containsKey("page") ? number(body.get("page")) : 1;
            size = body.containsKey("pageSize") ? number(body.get("pageSize")) : 10;
        } catch (RuntimeException error) { throw new ApiException(400, "页码无效"); }
        if (index < 1 || size < 1 || size > 50 || (long) (index - 1) * size > Integer.MAX_VALUE)
            throw new ApiException(400, "页码无效或每页超过 50 条");
        int offset = (index - 1) * size;
        int from = Math.min(offset, items.size());
        int to = Math.min(from + size, items.size());
        return map("items", items.subList(from, to), "total", items.size(), "page", index,
                "pageSize", size, "hasMore", to < items.size());
    }

    /**
     * 汇总当前用户的知识、文档和待办数量。
     */
    public Object overview(BusinessStore.Context c) {
        return map("unitCount", c.units.size(), "documentCount", c.array("documents").size(),
                "todoCount", todos(c).stream().filter(item -> !array(item.get("actions")).isEmpty()).count(),
                "scope", !ownCity(c).isEmpty() ? ownCity(c) : !ownLib(c).isEmpty() ? ownLib(c) : "专家认证");
    }

    /**
     * 筛选知识列表并分页，返回时按授权规则脱敏。
     */
    public Object listUnits(BusinessStore.Context c, Map<String, Object> filters) {
        String type = str(filters, "type");
        if (!type.isEmpty()) type = enumValue("unit_type", type);
        String source = str(filters, "source");
        if (!source.isEmpty()) source = enumValue("unit_source", source);
        String lib = str(filters, "lib");
        if (!lib.isEmpty()) enumValue("library_scope", lib);
        String level = str(filters, "level");
        if (!level.isEmpty()) enumValue("quality_level", level);
        final String sourceValue = source;
        List<Map<String, Object>> base = c.units.stream().filter(item -> visible(c, item))
                .filter(item -> !lib.equals("pub") || str(item, "lib").equals("通用库"))
                .filter(item -> !lib.equals("mine") || sameProvince(c, item))
                .filter(item -> !lib.equals("other") || (!str(item, "lib").equals("通用库") && !sameProvince(c, item)))
                .filter(item -> level.isEmpty() || level.equals("all") || str(item.get("lv")).equals(level))
                .filter(item -> sourceValue.isEmpty() || sourceValue.equals("all") || str(item, "how").equals(sourceValue))
                .filter(item -> str(filters, "keyword").isBlank() ||
                        (str(item, "title") + (locked(c, item, "access") ? "" : str(item, "content"))).contains(str(filters, "keyword").trim()))
                .toList();
        Map<String, Object> counts = new LinkedHashMap<>();
        // 类型计数基于当前库范围和权限筛选结果，在选中某个类型前统计，供前端展示各类型数量。
        Map<String, String> typeCodes = new HashMap<>();
        jdbc.query("SELECT code, stored_value FROM knowledge_enum_options WHERE category = 'unit_type'",
                row -> { typeCodes.put(row.getString(2), row.getString(1)); });
        for (Map<String, Object> item : base) {
            String stored = str(item, "type");
            String code = typeCodes.getOrDefault(stored, stored);
            counts.put(code, number(counts.getOrDefault(code, 0)) + 1);
        }
        final String typeValue = type;
        Map<String, Map<String, Object>> byId = c.units.stream().collect(Collectors.toMap(item -> str(item, "id"), item -> item));
        Set<String> included = base.stream().map(item -> str(item, "id")).collect(Collectors.toSet());
        List<Map<String, Object>> result = c.listOrder.stream().filter(included::contains).map(byId::get)
                .filter(item -> typeValue.isEmpty() || typeValue.equals("all") || str(item, "type").equals(typeValue))
                .map(item -> viewUnit(c, item)).toList();
        Map<String, Object> response = page(result, filters);
        response.put("counts", counts);
        return response;
    }

    /**
     * 检查流程可见性并返回单条知识详情。
     */
    public Object unitDetail(BusinessStore.Context c, String id) {
        Map<String, Object> item = unit(c, id);
        if (!visible(c, item)) throw new ApiException(403, "无权查看该知识单元");
        return viewUnit(c, item);
    }

    /**
     * 校验人工录入内容并确定初始审核阶段。
     */
    public Object addUnit(BusinessStore.Context c, Map<String, Object> input) {
        if (role(c).equals("ex")) throw new ApiException(403, "专家贡献需总部授权");
        String title = str(input, "title").trim();
        String content = str(input, "content").trim();
        if (title.isEmpty() || content.isEmpty() || !(input.get("src") instanceof String) || !(input.get("scope") instanceof String))
            throw new ApiException(400, "请填写有效的标题和内容");
        String type = enumValue("unit_type", str(input, "type"));
        if (type.equals("all")) throw new ApiException(400, "知识类型无效");
        String lib = ownLib(c);
        String city = ownCity(c);
        String scope = str(input, "scope").trim();
        Map<String, Object> item = map("id", id("N"), "type", type, "title", title,
                "content", content + (str(input, "attachmentName").isEmpty() ? "" : "\n补充材料：" + str(input, "attachmentName")),
                "src", str(input, "src").isBlank() ? "人工录入" : str(input, "src").trim(),
                "scope", (city.isEmpty() ? lib.equals("通用库") ? "全网" : lib : city) + (scope.isEmpty() ? "" : " · " + scope),
                "until", "2028-12", "by", c.actor(), "lib", lib.isEmpty() ? "通用库" : lib,
                "provinceCode", c.user.get("provinceCode"), "lv", 1,
                "stage", !city.isEmpty() ? "c0" : lib.equals("通用库") ? "g" : "p",
                "cites", 0, "hit", "—", "how", "人工录入", "log", new ArrayList<>());
        if (!city.isEmpty()) { item.put("city", city); item.put("cityCode", c.user.get("cityCode")); }
        String use = switch (type) {
            case "事实结论" -> "智能问答 · 八步法 6 报告";
            case "分析方法" -> "八步法 2 模型调度 · 动态图研判";
            case "问答对" -> "智能问答 · 评测集";
            case "研判案例" -> "八步法 5 会商相似案例";
            default -> "";
        };
        if (!use.isEmpty()) item.put("use", use);
        array(item.get("log")).add(List.of(today(), c.actor(), "人工录入", ""));
        array(item.get("log")).add(List.of(today(), city.isEmpty() ? lib.equals("通用库") ? "总部 知识运营组" : lib + "省公司" : city + "市公司",
                city.isEmpty() ? "本单位认可" : "地市确认", ""));
        c.units.addFirst(item);
        return viewUnit(c, item);
    }

    /**
     * 执行知识审核、专家认证、共享、引用和授权申请。
     */
    public Object unitAction(BusinessStore.Context c, String id, Map<String, Object> input) {
        Map<String, Object> item = unit(c, id);
        if (!visible(c, item)) throw new ApiException(403, "当前角色或状态不允许此操作");
        String action = str(input, "action");
        if (!actions(c, item).contains(action)) throw new ApiException(403, "当前角色或状态不允许此操作");
        String reason = str(input, "reason").trim();
        if (Set.of("reject-city", "reject-share", "certify", "reject-expert", "return-expert", "verify").contains(action) && reason.isEmpty())
            throw new ApiException(400, "请填写处理意见或验证结果");
        // label 进入知识操作日志；下面的状态分支负责阶段、质量等级及授权记录的实际变化。
        String label = Map.ofEntries(
                Map.entry("confirm-city", "地市确认"), Map.entry("revise-return", "修改后重新确认"), Map.entry("discard-city", "丢弃"),
                Map.entry("submit-province", "提交省级"), Map.entry("approve-province", "省级审核通过"),
                Map.entry("approve-province-expert", "省级审核通过并提请专家认证"), Map.entry("reject-city", "退回地市"),
                Map.entry("recognize", "省级认可"), Map.entry("reject-draft", "退回修改"), Map.entry("request-expert", "提请专家认证"),
                Map.entry("certify", "专家认证"), Map.entry("reject-expert", "提修改意见"), Map.entry("accept-expert", "省级认可专家认证"),
                Map.entry("return-expert", "退回专家修改"), Map.entry("verify", "后验验证"),
                Map.entry("request-share", "申请全网共享"), Map.entry("publish", "发布通用库"), Map.entry("trial", "通用库试用"),
                Map.entry("reject-share", "退回省级库"), Map.entry("cite", "引用"), Map.entry("request-access", "申请查看")
        ).get(action);
        switch (action) {
            case "confirm-city" -> { item.put("lv", 1); item.put("returnReason", ""); }
            case "revise-return" -> { if (reason.isEmpty()) throw new ApiException(400, "修改内容不能为空"); item.put("content", reason); item.put("lv", 1); item.put("returnReason", ""); }
            case "discard-city", "reject-draft" -> c.units.remove(item);
            case "submit-province" -> item.put("stage", "c1");
            case "approve-province", "approve-province-expert" -> {
                item.put("stage", "p"); item.put("lv", Math.max(1, number(item, "lv")));
                if (action.equals("approve-province-expert")) c.array("expertQueue").add(id);
            }
            case "reject-city" -> { item.put("stage", "c0"); item.put("returnReason", reason); }
            case "recognize" -> item.put("lv", 1);
            case "request-expert" -> c.array("expertQueue").add(id);
            case "certify" -> { item.put("lv", 2); item.put("expertReviewPending", str(item, "stage").equals("p")); c.array("expertQueue").remove(id); }
            case "reject-expert" -> { c.array("expertQueue").remove(id); item.put("returnReason", reason); if (!str(item, "city").isEmpty()) item.put("stage", "c0"); }
            case "accept-expert" -> item.put("expertReviewPending", false);
            case "return-expert" -> { item.put("lv", 1); item.put("expertReviewPending", false); c.array("expertQueue").add(id); }
            case "verify" -> { item.put("lv", 3); item.put("hit", reason); }
            case "request-share" -> {
                if (str(input, "shareScope").isEmpty()) throw new ApiException(400, "请选择共享范围");
                item.put("stage", "s"); item.put("shareScope", input.get("shareScope"));
            }
            case "publish", "trial" -> {
                String origin = str(item, "lib");
                item.put("origin", origin); item.put("lib", "通用库"); item.put("provinceCode", "HQ"); item.put("stage", "g");
                item.put("trial", action.equals("trial"));
                item.put("scope", action.equals("trial") ? "试用：吉林、黑龙江（源自" + origin + "）"
                        : (str(input, "shareScope").isEmpty() ? str(item, "shareScope").isEmpty() ? "全网" : str(item, "shareScope") : str(input, "shareScope")) + "（源自" + origin + "）");
            }
            case "reject-share" -> item.put("stage", "p");
            case "cite" -> item.put("cites", number(item, "cites") + 1);
            case "request-access" -> c.object("access").put(accessKey(c, id),
                    map("status", "pending", "from", ownLib(c), "lib", item.get("lib"), "unitId", id));
            default -> throw new ApiException(400, "操作无效");
        }
        if (!Set.of("discard-city", "reject-draft").contains(action)) {
            String note = !array(input.get("experts")).isEmpty()
                    ? "发送给 " + array(input.get("experts")).stream().map(Jsons::str).collect(Collectors.joining("、")) + " 专家认证"
                    : !reason.isEmpty() ? reason : str(input, "shareScope");
            array(item.get("log")).add(List.of(today(), c.actor(), label, note));
        }
        return viewUnit(c, item);
    }

    /**
     * 生成文档视图并附加授权状态和实体文件状态。
     */
    private Map<String, Object> viewDocument(BusinessStore.Context c, Map<String, Object> doc, boolean withFile) {
        Map<String, Object> view = copy(doc);
        boolean hidden = locked(c, doc, "documentAccess");
        String status = str(c.object("documentAccess").get(accessKey(c, str(doc, "id"))));
        if (str(doc, "status").equals("已抽取") && array(doc.get("candidates")).isEmpty() && !hidden) {
            List<Object> templates = array(object(seed.get("candidateTemplates")).get(str(doc, "type")));
            List<Object> preview = new ArrayList<>();
            for (int i = 0; i < Math.min(3, templates.size()); i++) {
                Map<String, Object> candidate = copy(object(templates.get(i)));
                candidate.put("id", str(doc, "id") + "-preview-" + i);
                candidate.put("status", "confirmed");
                preview.add(candidate);
            }
            view.put("candidates", preview);
        }
        if (hidden) view.put("candidates", List.of());
        view.put("locked", hidden);
        view.put("canExtract", manageDocument(c, doc));
        view.put("accessStatus", status.isEmpty() ? "none" : status);
        if (withFile) {
            Boolean exists = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM document_files WHERE document_id = ?)", Boolean.class, str(doc, "id"));
            view.put("hasFile", !hidden && Boolean.TRUE.equals(exists));
        }
        return view;
    }

    /**
     * 按库、类型、来源及关键词筛选文档并分页。
     */
    public Object listDocuments(BusinessStore.Context c, Map<String, Object> filters) {
        String lib = str(filters, "lib");
        String type = str(filters, "type");
        String source = str(filters, "source");
        String keyword = str(filters, "keyword").trim().toLowerCase();
        List<Map<String, Object>> docs = c.array("documents").stream().map(Jsons::object)
                .filter(doc -> !lib.equals("pub") || str(doc, "lib").equals("通用库"))
                .filter(doc -> !lib.equals("mine") || sameProvince(c, doc))
                .filter(doc -> !lib.equals("other") || (!str(doc, "lib").equals("通用库") && !sameProvince(c, doc)))
                .filter(doc -> type.isEmpty() || type.equals("all") || str(doc, "type").equals(type))
                .filter(doc -> source.isEmpty() || source.equals("all") || str(doc, "source").equals(source))
                .filter(doc -> keyword.isEmpty() || List.of("name", "type", "lib", "scene", "by", "status", "source", "uploadedAt")
                        .stream().map(key -> str(doc, key)).collect(Collectors.joining(" ")).toLowerCase().contains(keyword))
                .toList();
        Map<String, Object> result = page(docs, filters);
        result.put("items", array(result.get("items")).stream().map(Jsons::object).map(doc -> viewDocument(c, doc, true)).toList());
        return result;
    }

    /**
     * 检查授权后返回文档详情副本。
     */
    public Object documentDetail(BusinessStore.Context c, String id) {
        Map<String, Object> doc = document(c, id);
        if (locked(c, doc, "documentAccess")) throw new ApiException(403, "无权查看该文档");
        return copy(doc);
    }

    /**
     * 为跨省文档创建待审批授权申请。
     */
    public Object requestDocumentAccess(BusinessStore.Context c, String id) {
        Map<String, Object> doc = document(c, id);
        if (Set.of("hq", "ex").contains(role(c)) || sameProvince(c, doc) || str(doc, "lib").equals("通用库"))
            throw new ApiException(400, "该文档无需授权");
        String key = accessKey(c, id);
        String existing = str(c.object("documentAccess").get(key));
        if (existing.equals("granted")) return "该文档已授权";
        if (existing.equals("pending")) return "授权申请已提交";
        // 文档授权状态按“申请方:文档 ID”保存，待办列表据此生成所属省的审批事项。
        c.object("documentAccess").put(key, "pending");
        c.object("documentAccessRequestedAt").put(key, System.currentTimeMillis());
        c.object("documentAccessRequestedBy").put(key, c.actor());
        return "已申请授权";
    }

    /**
     * 由文档所属省级用户处理授权申请。
     */
    public Object decideDocumentAccess(BusinessStore.Context c, String id, String requester, Map<String, Object> body) {
        Map<String, Object> doc = document(c, id);
        if (!requester.matches("[a-zA-Z0-9-]{2,64}") || !(body.get("granted") instanceof Boolean))
            throw new ApiException(400, "文档授权参数无效");
        String key = requester + ":" + id;
        if (!ownCity(c).isEmpty() || !sameProvince(c, doc) || !str(c.object("documentAccess").get(key)).equals("pending"))
            throw new ApiException(403, "无权处理该文档授权申请");
        if (!bool(body.get("granted")) && str(body, "reason").isBlank()) throw new ApiException(400, "拒绝时请填写原因");
        String status = bool(body.get("granted")) ? "granted" : "denied";
        c.object("documentAccess").put(key, status);
        return status;
    }

    /**
     * 校验文件及标签，分别保存文档元数据和文件内容。
     */
    public Map<String, Object> upload(BusinessStore.Context c, String filename, String mediaType, byte[] bytes,
            String type, String scene, List<String> tags) {
        if (role(c).equals("ex")) throw new ApiException(403, "专家贡献需总部授权");
        if (filename.isBlank() || type.isBlank() || tags.isEmpty()) throw new ApiException(400, "请选择文件、类型和标签");
        if (!filename.toLowerCase().matches(".*\\.(pdf|docx|xls|xlsx)$")) throw new ApiException(400, "只支持 PDF、DOCX 和 Excel 文件");
        if (bytes.length > 20 * 1024 * 1024) throw new ApiException(413, "上传文件不能超过 20MB");
        Map<String, Object> doc = map("id", id("D"), "name", filename.trim(),
                "size", String.format(java.util.Locale.ROOT, "%.1f MB", bytes.length / 1024.0 / 1024.0),
                "type", type, "lib", ownLib(c), "provinceCode", c.user.get("provinceCode"),
                "scene", scene.isBlank() ? tags.getFirst() : scene, "by", c.actor(), "uploadedAt", today(),
                "extractedCount", 0, "status", "待抽取", "source", "本库上传", "tags", tags, "candidates", new ArrayList<>());
        if (!ownCity(c).isEmpty()) doc.put("cityCode", c.user.get("cityCode"));
        c.array("documents").addFirst(doc);
        // 文档列表只保存元数据；原文件由 document_files 的 bytea 字段独立保存。
        jdbc.update("INSERT INTO document_files (document_id, filename, media_type, contents) VALUES (?, ?, ?, ?)",
                doc.get("id"), filename, mediaType, bytes);
        return doc;
    }

    /**
     * 检查下载权限后读取文档文件内容。
     */
    public byte[] download(BusinessStore.Context c, String id) {
        Map<String, Object> doc = document(c, id);
        if (locked(c, doc, "documentAccess")) throw new ApiException(403, "无权下载该文档");
        List<byte[]> files = jdbc.query("SELECT contents FROM document_files WHERE document_id = ?",
                (row, index) -> row.getBytes(1), id);
        if (files.isEmpty()) throw new ApiException(404, "文件不存在");
        return files.getFirst();
    }

    /**
     * 读取下载时使用的原始文件名。
     */
    public String filename(String id) {
        List<String> files = jdbc.query("SELECT filename FROM document_files WHERE document_id = ?",
                (row, index) -> row.getString(1), id);
        if (files.isEmpty()) throw new ApiException(404, "文件不存在");
        return files.getFirst();
    }

    /**
     * 同步原型成果库文档元数据，不生成实体文件。
     */
    public Object syncPublished(BusinessStore.Context c) {
        if (role(c).equals("ex")) throw new ApiException(403, "当前角色不能同步成果");
        String lib = ownLib(c);
        String code = str(c.user, "provinceCode");
        if (c.array("documents").stream().map(Jsons::object).anyMatch(doc -> str(doc, "id").equals("CG-" + code + "-0"))) return 0;
        String prefix = lib.equals("通用库") ? "全网" : lib;
        String[][] entries = {
                {"【成果】2026 年三季度" + prefix + "用电形势分析（优秀成果）.pdf", "常规报告", "月度运行分析", "3.0 MB", "044"},
                {"【成果】" + prefix + "迎峰度夏负荷预测工作经验.docx", "专题报告", "迎峰度夏", "1.6 MB", "051"},
                {"【成果】高载能企业用电监测方法.pdf", "专题报告", "高载能", "2.2 MB", "058"}
        };
        for (int i = 0; i < entries.length; i++) {
            String[] entry = entries[i];
            // 成果库同步目前只生成可展示的原型元数据，不向 document_files 写入实体文件。
            Map<String, Object> doc = map("id", "CG-" + code + "-" + i, "name", entry[0], "type", entry[1], "lib", lib,
                    "provinceCode", code, "scene", entry[2], "size", entry[3],
                    "by", "成果库同步 · CG-" + code + "-2026-" + entry[4], "uploadedAt", "2026-11-28",
                    "extractedCount", 0, "status", "待抽取", "source", "经验成果库", "tags", List.of(entry[2]), "candidates", new ArrayList<>());
            if (!ownCity(c).isEmpty()) doc.put("cityCode", c.user.get("cityCode"));
            c.array("documents").addFirst(doc);
        }
        return 3;
    }

    /**
     * 检测是否启用了真实 AI 抽取。
     */
    public boolean aiConfigured() { return ai.configured(); }

    /**
     * 检查文档管理权限，并返回用于 AI 解析的文档副本。
     */
    public Map<String, Object> extractableDocument(BusinessStore.Context c, String id) {
        Map<String, Object> doc = document(c, id);
        if (!manageDocument(c, doc)) throw new ApiException(403, "无权抽取该文档");
        return copy(doc);
    }

    /**
     * 读取原始文件、解析文字并调用 AI 生成候选知识。
     */
    public List<Map<String, Object>> aiCandidates(Map<String, Object> doc, Map<String, Object> body, String id) {
        List<String> selected = array(body.get("selectedTypes")).stream().map(Jsons::str).toList();
        if (selected.stream().anyMatch(type -> !List.of("事实结论", "因素机理", "分析方法", "问答对", "研判案例").contains(type)))
            throw new ApiException(400, "知识类型参数无效");
        List<Map<String, Object>> files = jdbc.query("SELECT filename, contents FROM document_files WHERE document_id = ?",
                (row, index) -> map("filename", row.getString(1), "contents", row.getBytes(2)), id);
        if (files.isEmpty()) throw new ApiException(400, "该文档没有可解析的原文件");
        Map<String, Object> file = files.getFirst();
        String text = ai.extractText(str(file, "filename"), (byte[]) file.get("contents"));
        if (text.isBlank()) throw new ApiException(400, "文档没有可提取的文字，请上传可复制文字的文件");
        return ai.candidates(str(file, "filename"), str(doc, "type"), selected, text);
    }

    /**
     * 按 AI 结果或原型模板生成待校核候选列表。
     */
    public Object extraction(BusinessStore.Context c, String id, Map<String, Object> body, List<Map<String, Object>> aiCandidates) {
        Map<String, Object> doc = document(c, id);
        if (!manageDocument(c, doc)) throw new ApiException(403, "无权抽取该文档");
        List<Object> selected = array(body.get("selectedTypes"));
        List<String> allowed = List.of("事实结论", "因素机理", "分析方法", "问答对", "研判案例");
        if (selected.stream().anyMatch(type -> !allowed.contains(str(type)))) throw new ApiException(400, "知识类型参数无效");
        Map<String, Object> templates = object(seed.get("candidateTemplates"));
        List<Object> defaults = array(templates.get(str(doc, "type")));
        List<Object> types = selected.isEmpty() ? array(c.object("typeTemplates").get(str(doc, "type"))) : selected;
        List<Object> candidates;
        // 有 AI 结果时直接使用；否则依据文档类型和已选知识类型从种子模板生成候选。
        if (aiCandidates != null) candidates = new ArrayList<>(aiCandidates);
        else if (!selected.isEmpty() || defaults.isEmpty()) {
            candidates = templates.values().stream().flatMap(value -> array(value).stream())
                    .filter(value -> types.contains(str(object(value), "type")))
                    .collect(Collectors.collectingAndThen(Collectors.toMap(value -> str(object(value), "type") + ":" + str(object(value), "title"),
                            value -> value, (first, second) -> first, LinkedHashMap::new), values -> new ArrayList<>(values.values())));
        } else candidates = defaults;
        if (candidates.isEmpty()) throw new ApiException(400, "所选模板没有可抽取的知识类型");
        List<Object> pending = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Map<String, Object> item = copy(object(candidates.get(i)));
            item.put("id", id + "-C" + (i + 1));
            item.put("status", "pending");
            pending.add(item);
        }
        doc.put("candidates", pending); doc.put("extractionMode", aiCandidates == null ? "template" : "ai"); doc.put("status", "待逐条校核");
        return copy(doc);
    }

    /**
     * 确认、丢弃或撤销一条候选知识的校核结果。
     */
    public Object reviewCandidate(BusinessStore.Context c, String documentId, String candidateId, Map<String, Object> body) {
        Map<String, Object> doc = document(c, documentId);
        if (!manageDocument(c, doc)) throw new ApiException(403, "无权校核该文档");
        if (!str(doc, "status").equals("待逐条校核")) throw new ApiException(400, "文档当前不在校核阶段");
        Map<String, Object> candidate = array(doc.get("candidates")).stream().map(Jsons::object)
                .filter(item -> str(item, "id").equals(candidateId)).findFirst()
                .orElseThrow(() -> new ApiException(400, "候选知识当前状态不可处理"));
        String action = str(body, "action");
        if (action.equals("undo")) {
            if (str(candidate, "status").equals("pending")) throw new ApiException(400, "候选知识当前状态不可处理");
            candidate.put("status", "pending"); candidate.remove("discardReason");
        } else {
            if (!str(candidate, "status").equals("pending") || !Set.of("confirm", "discard").contains(action))
                throw new ApiException(400, "候选知识当前状态不可处理");
            if (action.equals("discard") && str(body, "reason").isBlank()) throw new ApiException(400, "丢弃候选知识时请填写原因");
            if (action.equals("confirm")) {
                String content = body.containsKey("content") ? str(body, "content") : str(candidate, "content");
                if (content.isBlank()) throw new ApiException(400, "候选知识正文不能为空");
                candidate.put("content", content);
            }
            candidate.put("status", action.equals("confirm") ? "confirmed" : "discarded");
            if (action.equals("discard")) candidate.put("discardReason", str(body, "reason").trim());
        }
        return copy(doc);
    }

    /**
     * 把已确认候选写入知识库，并更新文档抽取状态。
     */
    public Object completeExtraction(BusinessStore.Context c, String id) {
        Map<String, Object> doc = document(c, id);
        if (!manageDocument(c, doc)) throw new ApiException(403, "无权完成该文档入库");
        if (!str(doc, "status").equals("待逐条校核")) throw new ApiException(400, "文档当前不在校核阶段");
        List<Map<String, Object>> confirmed = array(doc.get("candidates")).stream().map(Jsons::object)
                .filter(item -> str(item, "status").equals("confirmed")).toList();
        if (confirmed.isEmpty()) throw new ApiException(400, "请至少确认一条候选知识");
        // 每条已确认候选都生成独立知识 ID，并继承文档所属库和当前用户的审核起点。
        for (int i = 0; i < confirmed.size(); i++) {
            Map<String, Object> candidate = confirmed.get(i);
            String scope = (ownCity(c).isEmpty() ? ownLib(c) : ownCity(c)) + " · " + array(doc.get("tags")).stream().map(Jsons::str).collect(Collectors.joining("、"));
            Map<String, Object> item = map("id", id("N") + "-" + i, "type", candidate.get("type"), "title", candidate.get("title"),
                    "content", candidate.get("content"), "src", str(doc, "name") + " · " + str(candidate, "src"),
                    "scope", scope, "until", "2028-12", "by", c.actor(), "lib", doc.get("lib"),
                    "provinceCode", doc.get("provinceCode"), "lv", 1, "stage", ownCity(c).isEmpty() ? str(doc, "lib").equals("通用库") ? "g" : "p" : "c0",
                    "cites", 0, "hit", "—", "how", "文档抽取", "use", "待调用",
                    "log", new ArrayList<>(List.of(List.of(today(), c.actor(), "抽取确认", "来自" + str(doc, "name") + "，置信度 " + str(candidate, "conf")))));
            if (!ownCity(c).isEmpty()) { item.put("city", ownCity(c)); item.put("cityCode", c.user.get("cityCode")); }
            c.units.addFirst(item);
        }
        doc.put("extractedCount", number(doc, "extractedCount") + confirmed.size());
        doc.put("status", "已抽取");
        return confirmed.size();
    }

    /**
     * 搜索可见知识并返回原型问答结果；当前不是通用 AI 问答。
     */
    public Object ask(BusinessStore.Context c, String question) {
        String text = question.trim();
        if (text.isEmpty()) throw new ApiException(400, "请输入问题");
        // 先保留原型场景的关键词匹配，再搜索用户可见知识；这不是调用外部问答模型。
        String key = text.contains("关税") ? "a2" : text.matches(".*(农排|灌溉).*") ? "a4"
                : text.matches(".*(空调|度夏).*") ? "a3" : text.matches(".*(回落|增速|为什么).*") ? "a1" : "";
        String query = text.toLowerCase();
        List<Map<String, Object>> matches = c.units.stream().filter(item -> visible(c, item))
                .filter(item -> str(item, "title").toLowerCase().contains(query)
                        || (!locked(c, item, "access") && str(item, "content").toLowerCase().contains(query)))
                .sorted(Comparator.comparingInt((Map<String, Object> item) -> str(item, "title").equalsIgnoreCase(query) ? 0 : 1)
                        .thenComparing(item -> locked(c, item, "access") ? 1 : 0))
                .limit(5).map(item -> viewUnit(c, item)).toList();
        if (!matches.isEmpty() && !array(seed.get("questions")).contains(text))
            return map("kind", "similar", "question", text, "matchedUnit", matches.getFirst(), "matchedUnits", matches, "references", List.of());
        if (key.isEmpty()) return map("kind", "none", "question", text, "references", List.of());
        String matchedId = Map.of("a2", "Q1", "a3", "Q2", "a4", "Q3").get(key);
        if (key.equals("a4") && c.units.stream().noneMatch(item -> str(item, "id").equals("Q3SIM76"))) {
            Map<String, Object> item = copy(unit(c, "Q3"));
            item.put("id", "Q3SIM76");
            item.put("title", "赤峰农排用电提前开机是什么原因？");
            item.put("content", "标准回答：赤峰 4 月降水偏少、墒情低于 55% 的天数比常年多约 5 天，机井提前开机；赤峰复盘显示干旱年份灌溉持续约 9 天，高于规则默认 7 天。\n所用：农排开机规则、墒情站数据、赤峰 5 月复盘");
            item.put("cites", 1);
            c.units.add(item);
        }
        Map<String, Object> answer = map("kind", matchedId == null ? "generated" : "similar", "question", text,
                "answer", object(object(seed.get("answers")).get(key)));
        List<Object> refs = array(object(object(seed.get("answers")).get(key)).get("refs"));
        answer.put("references", refs.stream().map(value -> viewUnit(c, unit(c, str(value)))).toList());
        if (matchedId != null) {
            answer.put("matchedUnit", viewUnit(c, unit(c, matchedId)));
            List<Object> matched = new ArrayList<>();
            matched.add(viewUnit(c, unit(c, matchedId)));
            if (key.equals("a4")) matched.add(viewUnit(c, unit(c, "Q3SIM76")));
            answer.put("matchedUnits", matched);
        }
        return answer;
    }

    /**
     * 处理问答采用、修订、确认入库、反馈和转交补充。
     */
    public Object qaAction(BusinessStore.Context c, Map<String, Object> input) {
        String action = str(input, "action");
        String question = str(input, "question");
        switch (action) {
            case "adopt", "revise" -> {
                Map<String, Object> item = unit(c, str(input, "unitId"));
                if (!str(item, "type").equals("问答对") || !visible(c, item) || locked(c, item, "access")) throw new ApiException(403, "不能采用该问答");
                if (action.equals("revise")) {
                    String content = str(input, "content").trim();
                    if (content.isEmpty()) throw new ApiException(400, "请填写修改后的回答");
                    List<Object> versions = array(item.computeIfAbsent("versions", unused -> new ArrayList<>()));
                    int version = item.containsKey("version") ? number(item, "version") : 1;
                    versions.add(map("version", version, "content", item.get("content"), "at", today()));
                    item.put("version", version + 1);
                    item.put("content", content);
                }
                item.put("cites", number(item, "cites") + 1);
                array(item.get("log")).add(List.of(today(), c.actor(), action.equals("adopt") ? "采用问答" : "修订并采用", "问题：" + question));
            }
            case "confirm" -> {
                if (role(c).equals("ex")) throw new ApiException(403, "专家贡献需总部授权");
                String content = str(input, "content").trim();
                if (content.isEmpty()) throw new ApiException(400, "请填写确认后的回答");
                Map<String, Object> item = map("id", id("N"), "type", "问答对", "title", question, "content", content,
                        "src", "智能问答 · " + c.actor(), "scope", ownCity(c).isEmpty() ? ownLib(c).isEmpty() ? "全网" : ownLib(c) : ownCity(c),
                        "until", "2028-12", "by", c.actor(), "lib", ownLib(c).isEmpty() ? "通用库" : ownLib(c),
                        "lv", 1, "stage", ownCity(c).isEmpty() ? ownLib(c).equals("通用库") ? "g" : "p" : "c0",
                        "cites", 0, "hit", "—", "how", "流程沉淀", "use", "智能问答 · 评测集",
                        "log", new ArrayList<>(List.of(List.of(today(), c.actor(), "问答确认入库", ""))));
                item.put("provinceCode", c.user.get("provinceCode"));
                if (!ownCity(c).isEmpty()) { item.put("city", ownCity(c)); item.put("cityCode", c.user.get("cityCode")); }
                c.units.addFirst(item);
                c.state.put("evaluationCount", number(c.state, "evaluationCount") + 1);
            }
            case "good", "bad" -> {
                List<Map<String, Object>> references = new ArrayList<>();
                if (action.equals("good")) {
                    List<Object> refs = input.containsKey("referenceIds") ? array(input.get("referenceIds"))
                            : str(input, "unitId").isEmpty() ? List.of() : List.of(input.get("unitId"));
                    for (Object ref : new LinkedHashSet<>(refs)) {
                        Map<String, Object> item = unit(c, str(ref));
                        if (!visible(c, item) || locked(c, item, "access")) throw new ApiException(403, "无权引用该知识");
                        references.add(item);
                    }
                }
                c.array("feedback").add(map("question", question, "helpful", action.equals("good"), "at", today()));
                references.forEach(item -> item.put("cites", number(item, "cites") + 1));
            }
            case "evaluate" -> {
                if (!c.array("evaluated").contains(question)) {
                    c.array("evaluated").add(question);
                    c.state.put("evaluationCount", number(c.state, "evaluationCount") + 1);
                }
            }
            case "delegate" -> {
                // 兼容新版 recipients 和旧版 assignees 参数，分别给每位补充人生成待办。
                List<Object> targets = array(input.get("recipients"));
                if (targets.isEmpty()) {
                    List<Object> roles = array(input.get("assignees"));
                    if (roles.isEmpty() && !str(input, "assignee").isEmpty()) roles.add(input.get("assignee"));
                    targets = roles.stream().map(value -> (Object) map("role", value,
                            "name", str(value).equals("ex") ? str(input, "assigneeNames").isEmpty() ? "王教授" : str(input, "assigneeNames") : str(value))).toList();
                }
                if (targets.isEmpty()) throw new ApiException(400, "请选择补充人");
                for (int i = 0; i < targets.size(); i++) {
                    Map<String, Object> recipient = object(targets.get(i));
                    c.array("supplements").add(map("id", id("SUP-") + "-" + i, "question", question,
                            "from", role(c), "fromName", c.actor(), "assignee", recipient.get("role"),
                            "assigneeName", recipient.get("name"), "note", str(input, "content").trim()));
                }
            }
            default -> throw new ApiException(400, "问答操作无效");
        }
        return map("evaluationCount", c.state.get("evaluationCount"));
    }

    /**
     * 维护统一分类、省级扩展标签及文档类型申请。
     */
    public Object taxonomyAction(BusinessStore.Context c, Map<String, Object> input) {
        String action = str(input, "action");
        String name = str(input, "name").trim();
        String group = str(input, "group");
        String target = str(input, "target").trim();
        if (!Set.of("add-unified", "rename-unified", "merge-unified", "add-extension", "request-type", "approve-type", "reject-type",
                "request-unified", "confirm-extension", "include-unified", "keep-provincial").contains(action))
            throw new ApiException(400, "操作无效");
        if (name.isEmpty()) throw new ApiException(400, "请填写名称");
        boolean provinceUser = !Set.of("hq", "ex").contains(role(c)) && ownCity(c).isEmpty() && !ownLib(c).isEmpty();
        Map<String, Object> taxonomy = c.object("taxonomy");
        List<Object> unified = array(taxonomy.get(group));
        List<Object> extensions = c.array("extensions");
        if (Set.of("add-unified", "rename-unified", "merge-unified", "include-unified", "keep-provincial", "approve-type", "reject-type")
                .contains(action) && !role(c).equals("hq")) throw new ApiException(403, "仅总部可维护统一体系");
        if (Set.of("add-unified", "rename-unified", "merge-unified").contains(action) && !taxonomy.containsKey(group))
            throw new ApiException(400, "请选择统一分类");
        switch (action) {
            case "add-unified" -> {
                if (unified.contains(name)) throw new ApiException(400, "该分类已存在");
                if (group.equals("文档类型") && array(input.get("templates")).isEmpty()) throw new ApiException(400, "请选择抽取模板");
                unified.add(name);
                if (group.equals("文档类型")) c.object("typeTemplates").put(name, input.get("templates"));
            }
            case "rename-unified", "merge-unified" -> {
                if (!unified.contains(name) || target.isEmpty() || target.equals(name)) throw new ApiException(400, "请选择有效目标");
                if (action.equals("merge-unified") && !unified.contains(target)) throw new ApiException(400, "请选择已有分类");
                if (action.equals("rename-unified") && unified.contains(target)) throw new ApiException(400, "新名称已存在");
                List<Object> changed = unified.stream().map(item -> item.equals(name) ? target : item).distinct().toList();
                taxonomy.put(group, new ArrayList<>(changed));
                if (group.equals("文档类型") && c.object("typeTemplates").containsKey(name)) {
                    c.object("typeTemplates").putIfAbsent(target, c.object("typeTemplates").get(name));
                    c.object("typeTemplates").remove(name);
                }
            }
            case "add-extension" -> {
                if (Set.of("hq", "ex").contains(role(c)) || ownLib(c).isEmpty()) throw new ApiException(403, "仅省市用户可添加扩展标签");
                if (!array(taxonomy.get("场景")).contains(group) && !array(taxonomy.get("九大类因素")).contains(group))
                    throw new ApiException(400, "请选择有效的场景或因素分类");
                if (extensions.stream().map(Jsons::object).anyMatch(item -> str(item, "t").equals(name) && str(item, "prov").equals(ownLib(c))))
                    throw new ApiException(400, "该标签已存在");
                extensions.add(map("t", name, "parent", group,
                        "unit", ownCity(c).isEmpty() ? ownLib(c) : ownCity(c), "prov", ownLib(c), "n", 0,
                        "st", ownCity(c).isEmpty() ? "本省可用" : "待省确认"));
            }
            case "request-type" -> {
                if (Set.of("hq", "ex").contains(role(c)) || !ownCity(c).isEmpty()) throw new ApiException(403, "仅省级可申请");
                if (c.array("typeRequests").stream().map(Jsons::object).anyMatch(item -> str(item, "name").equals(name) && str(item, "status").isEmpty()))
                    throw new ApiException(400, "该类型已申请");
                c.array("typeRequests").add(map("name", name, "unit", ownLib(c), "status", ""));
            }
            case "approve-type", "reject-type" -> {
                Map<String, Object> request = c.array("typeRequests").stream().map(Jsons::object)
                        .filter(item -> str(item, "name").equals(name) && str(item, "status").isEmpty()).findFirst()
                        .orElseThrow(() -> new ApiException(404, "申请不存在"));
                request.put("status", action.equals("approve-type") ? "已上线" : "已归入现有类型");
                if (action.equals("approve-type") && !array(taxonomy.get("文档类型")).contains(name)) {
                    array(taxonomy.get("文档类型")).add(name);
                    c.object("typeTemplates").put(name, array(input.get("templates")).isEmpty()
                            ? List.of("研判案例", "事实结论") : input.get("templates"));
                }
            }
            default -> {
                if (Set.of("request-unified", "confirm-extension").contains(action) && !provinceUser)
                    throw new ApiException(403, "仅省级用户可处理本省标签");
                String province = str(input, "province").trim();
                if (!role(c).equals("hq")) {
                    if (!province.isEmpty() && !province.equals(ownLib(c))) throw new ApiException(403, "无权处理其他省份标签");
                    province = ownLib(c);
                }
                final String selectedProvince = province;
                List<Map<String, Object>> matches = extensions.stream().map(Jsons::object)
                        .filter(item -> str(item, "t").equals(name) && (selectedProvince.isEmpty() || str(item, "prov").equals(selectedProvince))).toList();
                if (matches.isEmpty()) throw new ApiException(404, "本省标签不存在或无权处理");
                if (matches.size() > 1) throw new ApiException(400, "同名标签存在于多个省份，请指定省份");
                Map<String, Object> extension = matches.getFirst();
                String status = str(extension, "st");
                if (action.equals("request-unified") && (!ownCity(c).isEmpty() || !str(extension, "prov").equals(ownLib(c)) || !status.equals("本省可用")))
                    throw new ApiException(403, "仅本省可用标签可申请");
                if (action.equals("confirm-extension") && (!ownCity(c).isEmpty() || !str(extension, "prov").equals(ownLib(c)) || !status.equals("待省确认")))
                    throw new ApiException(403, "仅省级可确认");
                if (action.equals("include-unified") && !status.equals("申请纳入统一") && !(status.equals("本省可用") && number(extension, "n") >= 20))
                    throw new ApiException(400, "标签未达到纳入条件");
                if (action.equals("keep-provincial") && !status.equals("申请纳入统一")) throw new ApiException(400, "申请状态已变化");
                Map<String, String> transitions = Map.of("request-unified", "申请纳入统一", "confirm-extension", "本省可用",
                        "include-unified", "已纳入统一", "keep-provincial", "本省可用");
                if (!transitions.containsKey(action)) throw new ApiException(400, "操作无效");
                extension.put("st", transitions.get(action));
                if (action.equals("include-unified") && !array(taxonomy.get("场景")).contains(name)) array(taxonomy.get("场景")).add(name);
            }
        }
        if (Set.of("add-unified", "rename-unified", "merge-unified", "include-unified", "approve-type").contains(action)) {
            // 只有影响统一体系的动作增加版本记录，省内标签日常变更不进入该列表。
            List<Object> versions = c.array("taxonomyVersions");
            versions.addFirst("v2." + (versions.size() + 4) + " · " + today() + " · " + (group.isEmpty() ? "场景" : group) + " "
                    + name + " " + (action.equals("rename-unified") ? "改名为 " + target : action.equals("merge-unified") ? "合并到 " + target : "更新"));
        }
        return copy(taxonomy);
    }

    /**
     * 由省级用户确认或合并地市新增标签。
     */
    public Object tagDecision(BusinessStore.Context c, String name, Map<String, Object> body) {
        String action = str(body, "action");
        if (!Set.of("confirm", "merge").contains(action)) throw new ApiException(400, "操作无效");
        if (Set.of("hq", "ex").contains(role(c)) || !ownCity(c).isEmpty() || ownLib(c).isEmpty())
            throw new ApiException(403, "仅省级用户可处理本省标签");
        Map<String, Object> tag = c.array("extensions").stream().map(Jsons::object)
                .filter(item -> str(item, "t").equals(name) && str(item, "prov").equals(ownLib(c)) && str(item, "st").equals("待省确认"))
                .findFirst().orElseThrow(() -> new ApiException(403, "无权处理该标签"));
        if (action.equals("merge")) {
            String targetName = str(body, "target").trim();
            Map<String, Object> target = c.array("extensions").stream().map(Jsons::object)
                    .filter(item -> str(item, "t").equals(targetName) && str(item, "prov").equals(ownLib(c)) && str(item, "st").equals("本省可用"))
                    .findFirst().orElseThrow(() -> new ApiException(400, "请选择已有的本省标签"));
            tag.put("st", "已合并");
            tag.put("mergedInto", targetName);
            target.put("n", number(target, "n") + number(tag, "n"));
            for (Object value : c.array("documents")) {
                Map<String, Object> doc = object(value);
                if (str(doc, "lib").equals(ownLib(c))) doc.put("tags", array(doc.get("tags")).stream()
                        .map(item -> str(item).equals(name) ? targetName : item).distinct().toList());
            }
            for (Map<String, Object> unit : c.units) {
                if (!sameProvince(c, unit)) continue;
                String scope = str(unit, "scope");
                unit.put("scope", Arrays.stream(scope.split("(?<=[、·，,；;])|(?=[、·，,；;])", -1))
                        .map(part -> part.trim().equals(name) ? part.replace(name, targetName) : part).collect(Collectors.joining()));
            }
        } else tag.put("st", "本省可用");
        return tag.get("st");
    }

    /**
     * 组装运营看板，数量和贡献统计来自当前业务数据。
     */
    public Object operations(BusinessStore.Context c) {
        List<Map<String, Object>> tasks = new ArrayList<>();
        // 治理任务保留现有处理流程，完成状态来自可持久化的业务快照。
        String[][] templates = {
                {"dup", "疑似重复 3 组（同一气温弹性在 3 个省重复录入）", "合并", "✓ 已合并，保留最高等级版本"},
                {"exp", "12 条知识将于 30 天内过期", "通知贡献人", "✓ 已通知 9 位贡献人"},
                {"cls", "九大类因素分类核对：27 条未打类别", "自动补标", "✓ 已补标，待人工抽查"},
                {"rep", "生成 10 月运营月报（贡献、调用、命中率）", "生成", "✓ 月报已生成"}
        };
        for (String[] task : templates) tasks.add(map("id", task[0], "title", task[1], "action", task[2],
                "done", c.object("operationResults").getOrDefault(task[0], role(c).equals("hq") ? "" : "总部运营组负责")));
        long verified = c.units.stream().filter(item -> number(item, "lv") == 3).count();
        List<Object> kpis = List.of(
                map("label", "知识单元（全平台）", "value", String.valueOf(c.units.size()), "note", "已保存的知识单元总数"),
                map("label", "问答评测集", "value", number(c.state, "evaluationCount") + " 题", "note", "已加入评测集的问题"),
                map("label", "后验验证占比", "value", c.units.isEmpty() ? "0%" : Math.round(verified * 100.0 / c.units.size()) + "%", "note", "已验证 " + verified + " / 总数 " + c.units.size()),
                map("label", "研判后验命中率", "value", averageHit(c.units.stream().filter(item -> number(item, "lv") == 3).toList()), "note", "已填写百分比验证结果的平均值"));
        return map("kpis", kpis, "home", operationHome(c), "rank", contributionRank(c), "tasks", tasks, "taxonomy", copy(c.object("taxonomy")),
                "extensions", Jsons.parse(Jsons.write(map("v", c.array("extensions")))).get("v"),
                "taxonomyVersions", new ArrayList<>(c.array("taxonomyVersions")), "typeRequests", new ArrayList<>(c.array("typeRequests")));
    }

    private String averageHit(List<Map<String, Object>> units) {
        var values = units.stream().mapToDouble(item -> {
            var match = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[%％]").matcher(str(item, "hit"));
            return match.find() ? Double.parseDouble(match.group(1)) : Double.NaN;
        }).filter(value -> Double.isFinite(value) && value >= 0 && value <= 100).average();
        return values.isPresent() ? Math.round(values.getAsDouble()) + "%" : "—";
    }

    private Map<String, Object> operationHome(BusinessStore.Context c) {
        String title = role(c).equals("hq") ? "总部 · 知识运营视角"
                : role(c).equals("ex") ? "柔性专家 · " + c.actor()
                : !ownCity(c).isEmpty() ? ownCity(c) + "市公司 · " + ownLib(c) + "省级库房（地市）"
                : ownLib(c) + "省公司 · 我的库房";
        return map("title", title, "documentCount", c.array("documents").size(),
                "unitCount", c.units.stream().filter(item -> visible(c, item)).count(),
                "ruleCount", jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_rules", Long.class));
    }

    private List<Map<String, Object>> contributionRank(BusinessStore.Context c) {
        var groups = c.units.stream().filter(item -> visible(c, item))
                .collect(Collectors.groupingBy(item -> str(item, "by"), LinkedHashMap::new, Collectors.toList()));
        return groups.entrySet().stream().map(entry -> {
            List<Map<String, Object>> units = entry.getValue();
            return map("name", entry.getKey().isEmpty() ? "未署名" : entry.getKey(), "unit", str(units.getFirst(), "lib"),
                    "count", units.size(), "cites", units.stream().mapToInt(item -> number(item, "cites")).sum(), "hit", averageHit(units));
        }).sorted(Comparator.<Map<String, Object>>comparingDouble(item -> number(item, "cites")
                * (str(item, "hit").equals("—") ? 0 : Double.parseDouble(str(item, "hit").replace("%", ""))))
                .reversed().thenComparing(item -> str(item, "name"))).toList();
    }

    /** 当前身份的可处理待办和可申请共享知识，按现有权限规则生成。 */
    public List<Map<String, Object>> operationReminders(BusinessStore.Context c) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var todo : todos(c)) {
            if (array(todo.get("actions")).isEmpty()) continue;
            result.add(map("id", todo.get("id"), "title", todo.get("title"), "action", "todos", "label",
                    role(c).equals("ex") ? "去处理" : "去审核", "sourceId", todo.get("sourceId")));
        }
        c.units.stream().filter(item -> visible(c, item) && actions(c, item).contains("request-share")).findFirst().ifPresent(item ->
                result.add(map("id", "share-" + str(item, "id"), "title", "「" + str(item, "title") + "」已后验验证（" + str(item, "hit") + "），可申请全网共享",
                        "action", "share", "label", "去申请", "sourceId", item.get("id"))));
        if (!ownCity(c).isEmpty()) c.units.stream().filter(item -> sameCity(c, item) && str(item, "stage").equals("c1")).forEach(item ->
                result.add(map("id", "submitted-" + str(item, "id"), "title", "「" + str(item, "title") + "」省级审核中",
                        "action", "unit", "label", "查看", "sourceId", item.get("id"))));
        if (role(c).equals("hq") && c.object("operationResults").size() < 4)
            result.add(map("id", "governance", "title", "本月运营任务待处理", "action", "contribution", "label", "去处理", "sourceId", ""));
        return result;
    }

    /**
     * 由总部用户执行并记录运营任务结果。
     */
    public Object runOperation(BusinessStore.Context c, String id) {
        if (!role(c).equals("hq")) throw new ApiException(403, "仅总部知识运营组可处理");
        Map<String, String> done = Map.of("dup", "✓ 已合并，保留最高等级版本", "exp", "✓ 已通知 9 位贡献人",
                "cls", "✓ 已补标，待人工抽查", "rep", "✓ 月报已生成");
        if (!done.containsKey(id)) throw new ApiException(404, "运营任务不存在");
        c.object("operationResults").put(id, done.get(id));
        return done.get(id);
    }

    /**
     * 汇总知识审核、授权、问答补充和分类申请待办。
     */
    public List<Map<String, Object>> todos(BusinessStore.Context c) {
        List<Map<String, Object>> result = new ArrayList<>();
        // 待办从已有业务状态即时汇总：知识、授权、问答补充和分类申请没有独立待办表。
        for (Map<String, Object> item : c.units) {
            if (!visible(c, item)) continue;
            boolean pendingReview = pendingExpertReview(item);
            List<String> actions = actions(c, item).stream()
                    .filter(value -> !Set.of("cite", "request-share", "request-access", "verify", "request-expert").contains(value)).toList();
            if (actions.isEmpty()) continue;
            String stage = str(item, "stage");
            String category = stage.equals("s") ? "共享申请" : pendingReview ? "专家认证复核"
                    : !str(item, "returnReason").isEmpty() ? "退回修改" : "知识审核";
            String note = stage.equals("s") ? "申请范围：" + str(item, "shareScope") + " · 质量：" + item.get("lv") + " · 被引用 " + item.get("cites") + " 次"
                    : pendingReview ? "专家意见：" + lastLog(item, 3) : !str(item, "returnReason").isEmpty()
                    ? "退回意见：" + str(item, "returnReason") : "出处：" + str(item, "src") + " · 贡献：" + str(item, "by");
            Map<String, Object> todo = map("id", "unit-" + item.get("id"), "title", item.get("title"), "category", category,
                    "sourceId", item.get("id"), "actions", actions, "status", pendingReview ? "待省认可" : !str(item, "returnReason").isEmpty() ? "待修改" : stage,
                    "owner", item.get("by"), "content", item.get("content"), "note", note);
            if (stage.equals("s")) todo.put("checks", List.of("去重：通用库无相同知识", "口径：与总部规范一致", "后验：" + str(item, "hit"),
                    "适用范围：" + str(item, "shareScope") + "，需标注"));
            result.add(todo);
        }
        if (ownCity(c).isEmpty()) {
            for (var entry : c.object("access").entrySet()) {
                Map<String, Object> request = object(entry.getValue());
                if (!str(request, "status").equals("pending") || !sameProvince(c, unit(c, str(request, "unitId")))) continue;
                result.add(map("id", "access-" + entry.getKey(), "title", str(request, "from") + "申请查看「" + str(unit(c, str(request, "unitId")), "title") + "」",
                        "category", "授权申请", "sourceId", entry.getKey(), "actions", List.of("grant-access", "deny-access"),
                        "status", "待处理", "owner", request.get("from")));
            }
            if (!role(c).equals("ex")) for (var entry : c.object("documentAccess").entrySet()) {
                if (!str(entry.getValue()).equals("pending")) continue;
                String key = entry.getKey();
                Map<String, Object> doc = document(c, key.substring(key.indexOf(':') + 1));
                if (!sameProvince(c, doc)) continue;
                String requester = key.substring(0, key.indexOf(':'));
                String name = str(c.object("documentAccessRequestedBy").getOrDefault(key, requester));
                result.add(map("id", "document-access-" + key, "title", name + "申请查看文档「" + str(doc, "name") + "」",
                        "category", "文档授权", "sourceId", key, "actions", List.of("grant-document-access", "deny-document-access"),
                        "status", "待处理", "owner", name));
            }
        }
        for (Object value : c.array("supplements")) {
            Map<String, Object> item = object(value);
            boolean completed = !str(item, "content").isEmpty();
            if (!str(item, completed ? "from" : "assignee").equals(role(c))) continue;
            result.add(map("id", item.get("id"), "title", (completed ? "确认补充：" : "补充回答：") + str(item, "question"),
                    "category", "问答补充", "sourceId", item.get("id"), "actions", List.of(completed ? "confirm-supplement" : "complete-supplement"),
                    "status", completed ? "待提问人确认" : "待补充", "owner", item.getOrDefault("fromName", item.get("from")),
                    "content", item.get("content"), "note", item.get("note")));
        }
        if (!role(c).equals("hq") && !role(c).equals("ex") && ownCity(c).isEmpty()) for (Object value : c.array("extensions")) {
            Map<String, Object> item = object(value);
            if (str(item, "prov").equals(ownLib(c)) && str(item, "st").equals("待省确认"))
                result.add(map("id", "tag-" + item.get("prov") + ":" + item.get("t"), "title", item.get("unit") + "市新建标签「" + item.get("t") + "」",
                        "category", "标签", "sourceId", item.get("t"), "actions", List.of("confirm-tag", "merge-tag"),
                        "status", "待省确认", "owner", item.get("unit"), "province", item.get("prov")));
        }
        if (role(c).equals("hq")) {
            for (Object value : c.array("extensions")) {
                Map<String, Object> item = object(value);
                if (str(item, "st").equals("申请纳入统一")) result.add(map("id", "unified-" + item.get("prov") + ":" + item.get("t"),
                        "title", item.get("unit") + "申请将「" + item.get("t") + "」纳入统一体系", "category", "标签",
                        "sourceId", item.get("t"), "actions", List.of("approve-tag", "keep-tag"), "status", "待审核", "owner", item.get("unit"), "province", item.get("prov")));
            }
            for (Object value : c.array("typeRequests")) {
                Map<String, Object> item = object(value);
                if (str(item, "status").isEmpty()) result.add(map("id", "type-" + item.get("name"),
                        "title", item.get("unit") + "申请新增文档类型「" + item.get("name") + "」", "category", "文档类型",
                        "sourceId", item.get("name"), "actions", List.of("approve-type", "reject-type"), "status", "待审核", "owner", item.get("unit")));
            }
        }
        if (role(c).equals("ex")) {
            Map<String, Object> mention = c.object("expertMention");
            result.add(map("id", "expert-mention", "sourceId", "expert-mention", "category", "被 @",
                    "title", "福建 @ 你：关税从 10% 加到 25%，纺织用电弹性区间？",
                    "content", "专题报告抽取值：约 −0.7（区间 −0.9 ~ −0.5），置信度 78%。请给出你的判断区间。",
                    "note", "回填去向：福建会商室（八步法 5.2 因素区间）+ 关税传导模板 D-TARIFF 修订草稿",
                    "actions", mention.containsKey("reply") || mention.containsKey("transfer") ? List.of() : List.of("transfer-expert", "submit-reply"),
                    "status", mention.containsKey("reply") ? "✓ 已回复：" + mention.get("reply") : mention.containsKey("transfer")
                            ? "✓ 已转交给 " + array(mention.get("transfer")).stream().map(Jsons::str).collect(Collectors.joining("、")) : "待回复",
                    "owner", "福建"));
        }
        return result;
    }

    /**
     * 读取最近一条知识日志中的指定字段。
     */
    private String lastLog(Map<String, Object> item, int index) {
        List<Object> log = array(item.get("log"));
        return log.isEmpty() ? "—" : str(array(log.getLast()).get(index));
    }

    /**
     * 由资源所属省级用户处理知识查看申请。
     */
    public Object accessDecision(BusinessStore.Context c, String key, Map<String, Object> body) {
        Map<String, Object> request = object(c.object("access").get(key));
        if (!str(request, "status").equals("pending") || !sameProvince(c, unit(c, str(request, "unitId"))) || !ownCity(c).isEmpty())
            throw new ApiException(403, "无权处理该申请");
        if (!(body.get("granted") instanceof Boolean)) throw new ApiException(400, "授权参数无效");
        if (!bool(body.get("granted")) && str(body, "reason").isBlank()) throw new ApiException(400, "拒绝时请填写原因");
        String status = bool(body.get("granted")) ? "granted" : "denied";
        request.put("status", status);
        array(unit(c, str(request, "unitId")).get("log")).add(List.of(today(), c.actor(), status.equals("granted") ? "同意授权" : "拒绝授权", str(body, "reason")));
        return status;
    }

    /**
     * 专家处理被点名任务，可回复或转交。
     */
    public Object expertMention(BusinessStore.Context c, Map<String, Object> body) {
        if (!role(c).equals("ex")) throw new ApiException(403, "仅被邀请的专家可处理");
        Map<String, Object> mention = c.object("expertMention");
        if (mention.containsKey("reply") || mention.containsKey("transfer")) throw new ApiException(400, "该任务已处理");
        if (!array(body.get("transfer")).isEmpty()) mention.put("transfer", body.get("transfer"));
        else if (!str(body, "reply").isBlank()) mention.put("reply", str(body, "reply").trim());
        else throw new ApiException(400, "请先填写回复内容或选择转交专家");
        return copy(mention);
    }

    /**
     * 补充人提交回答，提问人确认后写入知识库。
     */
    public Object supplement(BusinessStore.Context c, String id, String action, Map<String, Object> body) {
        Map<String, Object> item = c.array("supplements").stream().map(Jsons::object)
                .filter(task -> str(task, "id").equals(id)).findFirst()
                .orElseThrow(() -> new ApiException(404, "补充任务不存在"));
        if (action.equals("complete")) {
            if (!str(item, "assignee").equals(role(c))) throw new ApiException(403, "无权处理该补充任务");
            if (str(body, "content").isBlank()) throw new ApiException(400, "请填写补充回答");
            item.put("content", str(body, "content").trim());
            return "已提交提问人确认";
        }
        if (!str(item, "from").equals(role(c)) || str(item, "content").isEmpty()) throw new ApiException(403, "无权确认该补充回答");
        qaAction(c, map("action", "confirm", "question", item.get("question"), "content", "标准回答：" + str(body, "content").trim()));
        c.array("supplements").remove(item);
        return "已确认入库";
    }

    /**
     * 筛选运营列表并分页，扩展标签受省份权限限制。
     */
    public Object operationList(BusinessStore.Context c, String list, Map<String, Object> filters) {
        if (list.equals("reminders")) return page(operationReminders(c), filters);
        if (list.equals("rules")) return page(jdbc.query("SELECT data FROM knowledge_rules ORDER BY id",
                (row, index) -> Jsons.parse(row.getString(1))), filters);
        if (!Set.of("rank", "tasks", "extensions", "taxonomyVersions", "typeRequests").contains(list)) throw new ApiException(404, "运营列表不存在");
        List<Object> items = array(object(operations(c)).get(list));
        if (list.equals("extensions")) items = items.stream().map(Jsons::object)
                .filter(item -> Set.of("hq", "ex").contains(role(c)) || str(item, "prov").equals(ownLib(c)))
                .filter(item -> str(filters, "status").isEmpty() || str(item, "st").equals(str(filters, "status")))
                .filter(item -> str(filters, "exclude").isEmpty() || !str(item, "t").equals(str(filters, "exclude")))
                .map(item -> (Object) item).toList();
        return page(items, filters);
    }

    /**
     * 按现有数据统计各库资产，并返回当前身份的权限说明。
     */
    public Object overviewList(BusinessStore.Context c, Map<String, Object> filters) {
        Set<String> names = new LinkedHashSet<>();
        names.add("通用库");
        names.addAll(jdbc.queryForList("SELECT name FROM organizations WHERE kind = 'province' ORDER BY code", String.class));
        c.units.forEach(item -> names.add(str(item, "lib")));
        c.array("documents").forEach(item -> names.add(str(object(item), "lib")));
        names.remove("");
        List<Map<String, Object>> result = new ArrayList<>();
        for (String name : names) {
            boolean mine = name.equals(ownLib(c));
            String permission = role(c).equals("hq") ? mine ? "维护" : "运营查看"
                    : role(c).equals("ex") ? "认证范围内可见" : name.equals("通用库") ? "只读调用"
                    : mine ? ownCity(c).isEmpty() ? "维护" : "本市上传 · 全省可读" : "目录可见 · 内容需授权";
            List<Map<String, Object>> units = c.units.stream().filter(item -> str(item, "lib").equals(name) && visible(c, item)).toList();
            result.add(map("name", name, "description", name.equals("通用库") ? "总部建设 · 全网共用" : "省级库", "mine", mine, "permission", permission,
                    "documents", c.array("documents").stream().filter(item -> str(object(item), "lib").equals(name)).count(),
                    "units", units.size(), "verified", units.stream().filter(item -> number(item, "lv") == 3).count()));
        }
        return page(result, filters);
    }
    /**
     * 返回指定原型样例列表的分页结果。
     */
    public Object samples(String key, Map<String, Object> filters) { return page(array(seed.get(key)), filters); }
    /**
     * 返回当前用户待办的分页结果。
     */
    public Object samplesFromTodos(BusinessStore.Context c, Map<String, Object> filters) { return page(todos(c), filters); }
    /**
     * 返回分类体系的副本。
     */
    public Object taxonomy(BusinessStore.Context c) { return copy(c.object("taxonomy")); }
    /**
     * 返回文档类型与抽取模板的副本。
     */
    public Object templates(BusinessStore.Context c) { return copy(c.object("typeTemplates")); }
}
