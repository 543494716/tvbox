package com.github.tvbox.osc.util;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

import okhttp3.Response;

/**
 * 读完(或关闭)时自动释放底层资源的输入流。
 *
 * <p>NanoHTTPD 把响应体写完后**不会**关闭交给它的 InputStream，
 * 直接把源流返回回去，OkHttp 连接与文件句柄就会一直不释放：
 * 电视端连续取流一段时间后，未关闭的连接/fd 越积越多，
 * 表现为"越播越卡"甚至直接断流。
 *
 * <p>本流在读到末尾或 close() 时自动把底层流(以及对应的 OkHttp {@link Response})收掉。
 */
public class AutoCloseInputStream extends FilterInputStream {

    private final Response response;
    private boolean closed;

    public AutoCloseInputStream(InputStream in) {
        this(in, null);
    }

    public AutoCloseInputStream(InputStream in, Response response) {
        super(in);
        this.response = response;
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        if (value < 0) closeQuietly();
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int value = super.read(buffer, offset, length);
        if (value < 0) closeQuietly();
        return value;
    }

    @Override
    public void close() throws IOException {
        closeQuietly();
    }

    /** 是否已经收掉(避免重复记录/重复触发回调) */
    public boolean isClosed() {
        return closed;
    }

    /** 幂等关闭：底层流 + OkHttp 响应(可空) */
    public void closeQuietly() {
        if (closed) return;
        closed = true;
        try {
            super.close();
        } catch (Throwable ignored) {
        }
        if (response != null) {
            try {
                response.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
