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
 * ???????????????? code?data?message ???
 */
@RestControllerAdvice
public class ApiErrors {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    /**
     * ? ApiException ??????????????????
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> known(ApiException error) {
        return ResponseEntity.status(error.status()).body(Jsons.map("code", error.status(), "data", null, "message", error.getMessage()));
    }

    /**
     * ? Spring ?????????? 413 ????????
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Object> oversized(MaxUploadSizeExceededException error) {
        return known(new ApiException(413, "上传文件不能超过 20MB"));
    }

    /**
     * ???????????????? 400?
     */
    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class})
    public ResponseEntity<Object> missing(Exception error) {
        return known(new ApiException(400, "请求参数无效"));
    }

    /**
     * ????????????????????????? 500 ???
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpected(Exception error) {
        LOG.error("Request failed", error);
        return ResponseEntity.internalServerError().body(Jsons.map("code", 500, "data", null, "message", "服务器错误"));
    }
}
