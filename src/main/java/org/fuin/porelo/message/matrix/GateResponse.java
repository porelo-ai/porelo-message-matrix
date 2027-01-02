package org.fuin.porelo.message.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** An HTTP answer; upstream refusals retain their original wire bytes. */
final class GateResponse {
    private final int status;
    private final byte[] body;
    private final byte[] wire;
    private final String location;

    /** What the homeserver said, for the gate alone; a client gets the body. */
    private final String refusal;

    /** Why the gate answers so, for its log. */
    private final String reason;

    GateResponse(final int status, final JsonNode body) {
        this(status, body.toString().getBytes(StandardCharsets.UTF_8), new byte[0], "", "", "");
    }

    private GateResponse(
            final int status,
            final byte[] body,
            final byte[] wire,
            final String location,
            final String refusal,
            final String reason) {
        this.status = status;
        this.body = body;
        this.wire = wire;
        this.location = location;
        this.refusal = refusal;
        this.reason = reason;
    }

    /** The homeserver's answer, with {@code refusal} its words without any secret. */
    static GateResponse upstream(final Wire.Reply reply, final String refusal) {
        final String errcode = reply.statusCode() < 400 ? "" : Refusal.errcode(reply.body());
        return new GateResponse(
                reply.statusCode(),
                reply.body(),
                reply.raw(),
                "",
                refusal,
                // One left out of the refusal is an echoed secret.
                refusal.contains(errcode) ? errcode : "");
    }

    /** The same answer to the client, with why it is given for the gate's log. */
    GateResponse because(final String why) {
        return new GateResponse(status, body, wire, location, refusal, why);
    }

    /** What the homeserver said, its status first; the status alone for an answer of the gate's. */
    String refusal() {
        return refusal.isEmpty() ? String.valueOf(status) : refusal;
    }

    /** Why the gate answers so, in words its log may hold; empty where the status says it. */
    String reason() {
        return reason;
    }

    static GateResponse error(final int status, final String code) {
        return error(status, code, "Request refused by the host's gate");
    }

    /** With {@code error}, the words a person is to read. */
    static GateResponse error(final int status, final String code, final String error) {
        return new GateResponse(
                status,
                MatrixClient.JSON.createObjectNode().put("errcode", code).put("error", error));
    }

    /** Names the login too, so nobody who acts for another takes it for that one's. */
    static GateResponse expelled(final String login) {
        return new GateResponse(
                403,
                MatrixClient.JSON
                        .createObjectNode()
                        .put("errcode", GateService.EXPELLED)
                        .put("error", "Request refused by the host's gate")
                        .put("login", login));
    }

    /** The answer to a browser's preflight, its headers those of {@link #write}. */
    static GateResponse preflight() {
        return new GateResponse(204, new byte[0], new byte[0], "", "", "");
    }

    static GateResponse redirect(final String location) {
        return new GateResponse(302, new byte[0], new byte[0], location, "", "");
    }

    int status() {
        return status;
    }

    JsonNode json() throws IOException {
        final JsonNode value;
        try {
            value = MatrixClient.JSON.readTree(body);
        } catch (final IOException ex) {
            // The parser's own message may quote the answer.
            throw new IOException("homeserver answered no JSON object", ex);
        }
        if (value == null || !value.isObject()) {
            throw new IOException("homeserver answered no JSON object");
        }
        return value;
    }

    void write(final OutputStream out, final boolean close) throws IOException {
        write(out, close, "");
    }

    /**
     * With {@code origin}, an allowed browser client's, named in the CORS headers; the homeserver's
     * own answers carry its own.
     */
    void write(final OutputStream out, final boolean close, final String origin)
            throws IOException {
        if (wire.length != 0) {
            out.write(wire);
        } else {
            final String head =
                    "HTTP/1.1 "
                            + status
                            + " "
                            + reason(status)
                            + (body.length == 0 ? "" : "\r\nContent-Type: application/json")
                            + "\r\nContent-Length: "
                            + body.length
                            + "\r\nCache-Control: no-store\r\n"
                            + (origin.isEmpty()
                                    ? ""
                                    : "Access-Control-Allow-Origin: "
                                            + origin
                                            + "\r\nAccess-Control-Allow-Methods: GET, HEAD,"
                                            + " POST, PUT, DELETE, OPTIONS"
                                            + "\r\nAccess-Control-Allow-Headers: X-Requested-With,"
                                            + " Content-Type, Authorization"
                                            + "\r\nVary: Origin\r\n")
                            + (close ? "Connection: close\r\n" : "")
                            + (location.isEmpty() ? "" : "Location: " + location + "\r\n")
                            + "\r\n";
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        }
        out.flush();
    }

    private static String reason(final int status) {
        return switch (status) {
            case 200 -> "OK";
            case 204 -> "No Content";
            case 302 -> "Found";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 409 -> "Conflict";
            default -> "Bad Gateway";
        };
    }
}
