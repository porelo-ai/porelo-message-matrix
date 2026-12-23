package org.fuin.porelo.message.matrix;

import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Observed;
import org.fuin.porelo.forge.http.Route;

/** Writes down everything an observer is told, one line for each request. */
final class RecordingObserver implements HttpObserver {

    private final Map<String, String> trace;

    private final List<StringBuilder> requests = new ArrayList<>();

    RecordingObserver() {
        this(Map.of());
    }

    /** Gives every request {@code trace} to send. */
    RecordingObserver(final Map<String, String> trace) {
        this.trace = trace;
    }

    synchronized List<String> requests() {
        return requests.stream().map(StringBuilder::toString).toList();
    }

    @Override
    public synchronized Observed begin(final Route route, final String host, final int port) {
        final StringBuilder told =
                new StringBuilder(route.target())
                        .append(' ')
                        .append(route.method())
                        .append(' ')
                        .append(route.template())
                        .append(" at ")
                        .append(host)
                        .append(':')
                        .append(port);
        requests.add(told);
        return new Observed() {
            @Override
            public Map<String, String> headers() {
                return trace;
            }

            @Override
            public void before(final Before before) {
                told.append(" before=").append(before);
            }

            @Override
            public void sent(final long bytes) {
                told.append(" sent=").append(bytes);
            }

            @Override
            public void answered(final int status, final HttpHeaders headers) {
                told.append(" status=").append(status);
                headers.map().forEach((name, values) -> told.append(name).append(values));
            }

            @Override
            public void ended(final long bytes) {
                told.append(" got=").append(bytes);
            }

            @Override
            public void failed(final String errorType) {
                told.append(" failed=").append(errorType);
            }

            @Override
            public void detail(final String key, final String value) {
                told.append(' ').append(key).append('=').append(value);
            }

            @Override
            public void detail(final String key, final long value) {
                detail(key, Long.toString(value));
            }

            @Override
            public void close() {
                told.append(" closed");
            }
        };
    }
}
