package com.knowledgebase.backend;

/**
 * 携带 HTTP 状态码与用户可读信息的业务异常。
 */
public class ApiException extends RuntimeException {
    private final int status;

    /**
     * 创建包含状态码和错误提示的异常。
     */
    public ApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    /**
     * 返回该异常对应的 HTTP 状态码。
     */
    public int status() {
        return status;
    }
}
