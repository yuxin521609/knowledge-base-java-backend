package com.knowledgebase.backend;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 解析上传文档并调用 AI 服务生成候选知识，支持 PDF、DOCX 和 Excel 文件。
 */
@Component
public class AiExtraction {
    private static final List<String> TYPES = List.of("事实结论", "因素机理", "分析方法", "问答对", "研判案例");
    private final Environment environment;

    public AiExtraction(Environment environment) {
        this.environment = environment;
    }

    /**
     * 判断是否配置了 AI 密钥；未配置时业务层使用模板候选。
     */
    public boolean configured() {
        String key = environment.getProperty("AI_API_KEY");
        return key != null && !key.isBlank();
    }

    /**
     * 按文件格式提取可复制的文本，无法解析时返回业务错误。
     */
    public String extractText(String filename, byte[] bytes) {
        String lower = filename.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".pdf")) {
                try (var document = Loader.loadPDF(bytes)) { return new PDFTextStripper().getText(document).trim(); }
            }
            if (lower.endsWith(".docx")) {
                try (var document = new XWPFDocument(new ByteArrayInputStream(bytes)); var reader = new XWPFWordExtractor(document)) {
                    return reader.getText().trim();
                }
            }
            if (lower.endsWith(".xlsx") || lower.endsWith(".xls")) {
                try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
                    // 保留工作表名和单元格显示值，方便模型在候选知识中引用来源。
                    DataFormatter formatter = new DataFormatter();
                    StringBuilder result = new StringBuilder();
                    for (var sheet : workbook) {
                        result.append("【").append(sheet.getSheetName()).append("】\n");
                        for (var row : sheet) {
                            for (var cell : row) result.append(formatter.formatCellValue(cell)).append(',');
                            result.append('\n');
                        }
                    }
                    return result.toString().trim();
                }
            }
            throw new ApiException(400, "暂不支持该文件类型的文本解析");
        } catch (ApiException error) { throw error; }
        catch (Exception error) {
            throw new ApiException(400, "文档解析失败");
        }
    }

    /**
     * 调用兼容 OpenAI 的聊天接口，并校验返回的知识类型、标题和正文。
     */
    public List<Map<String, Object>> candidates(String filename, String documentType, List<String> selectedTypes, String text) {
        String key = environment.getProperty("AI_API_KEY");
        String base = environment.getProperty("AI_BASE_URL", "https://api.openai.com/v1").replaceAll("/$", "");
        String model = environment.getProperty("AI_MODEL", "gpt-4o-mini");
        int timeout = Integer.parseInt(environment.getProperty("AI_TIMEOUT_MS", "120000"));
        List<String> allowed = selectedTypes.isEmpty() ? TYPES : selectedTypes;
        // 提示词约束输出结构和知识类型；正文截断防止单次请求无限增大。
        String prompt = "请从下面的业务文档中提取候选知识单元。文档类型：" + documentType + "。允许的知识类型："
                + String.join("、", allowed) + "。\n只返回 JSON，不要 Markdown，不要解释。格式必须是："
                + "{\"candidates\":[{\"type\":\"事实结论|因素机理|分析方法|问答对|研判案例\",\"title\":\"简短标题\","
                + "\"content\":\"完整、可独立使用的知识正文\",\"src\":\"原文页码、章节或表格位置\","
                + "\"confidence\":0.0,\"need\":\"需要人工确认的事项\"}]}\n"
                + "要求：只输出允许的知识类型；没有可靠依据的内容不要编造。每条候选知识须保留时间、地区、指标和数值。"
                + "confidence 为 0 到 1；src 尽量写出原文位置；表格保留原始数字和单位。\n文档正文：\n"
                + text.substring(0, Math.min(text.length(), 120000));
        String body = Jsons.write(Jsons.map("model", model, "temperature", 0.1,
                "response_format", Jsons.map("type", "json_object"), "messages", List.of(
                        Jsons.map("role", "system", "content", "你是企业知识库抽取助手，只输出符合要求的 JSON。"),
                        Jsons.map("role", "user", "content", prompt))));
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/chat/completions"))
                    .timeout(Duration.ofMillis(timeout)).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new ApiException(502, "AI 接口调用失败（HTTP " + response.statusCode() + "）");
            Map<String, Object> payload = Jsons.parse(response.body());
            List<Object> choices = Jsons.array(payload.get("choices"));
            if (choices.isEmpty()) throw new ApiException(502, "AI 未返回分析结果");
            String raw = Jsons.str(Jsons.object(Jsons.object(choices.getFirst()).get("message")), "content").trim();
            raw = raw.replaceFirst("(?is)^```(?:json)?\\s*", "").replaceFirst("(?s)\\s*```$", "");
            List<Map<String, Object>> candidates = new ArrayList<>();
            // 模型输出仍需逐条校验；不在允许范围内或缺少标题、正文的条目不会入库。
            for (Object value : Jsons.array(Jsons.parse(raw).get("candidates"))) {
                Map<String, Object> item = Jsons.object(value);
                String type = Jsons.str(item, "type");
                String title = Jsons.str(item, "title").trim();
                String content = Jsons.str(item, "content").trim();
                if (!allowed.contains(type) || title.isEmpty() || content.isEmpty()) continue;
                double confidence = item.get("confidence") instanceof Number n ? n.doubleValue() : 0;
                candidates.add(Jsons.map("type", type, "title", title, "content", content,
                        "src", Jsons.str(item, "src").isBlank() ? "AI 提取" : Jsons.str(item, "src"),
                        "conf", Math.round(Math.max(0, Math.min(1, confidence)) * 100) + "%",
                        "need", Jsons.str(item, "need").isBlank() ? "请核对原文依据" : Jsons.str(item, "need")));
            }
            if (candidates.isEmpty()) throw new ApiException(422, "AI 未提取出符合条件的候选知识");
            return candidates;
        } catch (ApiException error) { throw error; }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new ApiException(502, "AI 提取被中断"); }
        catch (Exception error) { throw new ApiException(502, "AI 提取失败"); }
    }
}
