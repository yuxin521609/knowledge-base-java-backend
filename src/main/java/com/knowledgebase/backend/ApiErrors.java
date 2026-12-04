package com.knowledgebase.backend;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * 统一把业务异常和未预期异常转换为接口错误响应。
 */
@RestControllerAdvice
public class ApiErrors {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    /**
     * 使用业务异常携带的状态码和提示返回错误。
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> known(ApiException error) {
        return ResponseEntity.status(error.status()).body(Jsons.map("code", error.status(), "data", null, "message", error.getMessage()));
    }

    /**
     * 上传文件超过限制时返回文件大小提示。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Object> oversized(MaxUploadSizeExceededException error) {
        return known(new ApiException(413, "上传文件不能超过 20MB"));
    }

    /**
     * 缺少表单参数或文件时返回参数错误。
     */
    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class})
    public ResponseEntity<Object> missing(Exception error) {
        return known(new ApiException(400, "请求参数无效"));
    }

    /**
     * 记录未预期异常，并向客户端返回通用服务器错误。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpected(Exception error) {
        LOG.error("Request failed", error);
        return ResponseEntity.internalServerError().body(Jsons.map("code", 500, "data", null, "message", "服务器错误"));
    }
}
