package com.swentao.lab.runtime;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;

/** 防止同一模型 POST 请求体被传输层再次写出。 */
final class SingleUseRequestBody extends RequestBody {
    private final RequestBody delegate;
    private final AtomicBoolean written = new AtomicBoolean();

    SingleUseRequestBody(RequestBody delegate) { this.delegate = delegate; }
    @Override public MediaType contentType() { return delegate.contentType(); }
    @Override public long contentLength() throws IOException { return delegate.contentLength(); }
    @Override public boolean isOneShot() { return true; }
    @Override public void writeTo(BufferedSink sink) throws IOException {
        if (!written.compareAndSet(false, true)) {
            throw new IOException("MODEL_POST_REPLAY_BLOCKED");
        }
        delegate.writeTo(sink);
    }
}
