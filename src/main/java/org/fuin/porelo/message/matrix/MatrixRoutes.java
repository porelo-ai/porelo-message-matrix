package org.fuin.porelo.message.matrix;

import java.util.Set;
import org.fuin.porelo.forge.http.Route;

/**
 * What this transport asks of a homeserver, as the Matrix specification and Synapse's administrator
 * API write it. An observer is told these names, never the address of a request.
 */
final class MatrixRoutes {

    private static final String TARGET = "matrix";

    private static final String CLIENT = "/_matrix/client/v3/";

    private static final String ROOM = CLIENT + "rooms/{roomId}";

    static final Route VERSIONS = get("/_matrix/client/versions");

    static final Route REGISTER_AVAILABLE = get(CLIENT + "register/available");

    static final Route REGISTER = post(CLIENT + "register");

    static final Route LOGIN = post(CLIENT + "login");

    static final Route LOGOUT = post(CLIENT + "logout");

    static final Route LOGOUT_ALL = post(CLIENT + "logout/all");

    static final Route DEVICES = get(CLIENT + "devices");

    static final Route DELETE_DEVICES = post(CLIENT + "delete_devices");

    static final Route WHOAMI = get(CLIENT + "account/whoami");

    static final Route SET_ACCOUNT_DATA = put(CLIENT + "user/{userId}/account_data/{type}");

    static final Route DISPLAY_NAME = get(CLIENT + "profile/{userId}/displayname");

    static final Route SET_DISPLAY_NAME = put(CLIENT + "profile/{userId}/displayname");

    static final Route SYNC = get(CLIENT + "sync");

    static final Route CREATE_ROOM = post(CLIENT + "createRoom");

    static final Route ROOM_OF_ALIAS = get(CLIENT + "directory/room/{roomAlias}");

    static final Route JOINED_ROOMS = get(CLIENT + "joined_rooms");

    static final Route JOIN = post(CLIENT + "join/{roomIdOrAlias}");

    static final Route LEAVE = post(ROOM + "/leave");

    static final Route INVITE = post(ROOM + "/invite");

    static final Route KICK = post(ROOM + "/kick");

    static final Route MEMBERS = get(ROOM + "/members");

    static final Route JOINED_MEMBERS = get(ROOM + "/joined_members");

    static final Route MESSAGES = get(ROOM + "/messages");

    static final Route EVENT = get(ROOM + "/event/{eventId}");

    static final Route CONTEXT = get(ROOM + "/context/{eventId}");

    static final Route STATE = get(ROOM + "/state/{eventType}");

    static final Route SET_STATE = put(ROOM + "/state/{eventType}");

    static final Route STATE_OF = get(ROOM + "/state/{eventType}/{stateKey}");

    static final Route SEND = put(ROOM + "/send/{eventType}/{txnId}");

    static final Route RECEIPT = post(ROOM + "/receipt/{receiptType}/{eventId}");

    /** The gate's own, which opens and closes a project's conversations. */
    static final Route CONVERSATION = post(GateService.CONVERSATION + "{verb}");

    static final Route USERNAME_AVAILABLE = get("/_synapse/admin/v1/username_available");

    static final Route LOGIN_AS = post("/_synapse/admin/v1/users/{userId}/login");

    static final Route SET_USER = put("/_synapse/admin/v2/users/{userId}");

    /** Answered to the administrator whether or not it is in the room. */
    static final Route ROOM_DETAILS = get("/_synapse/admin/v1/rooms/{roomId}");

    private MatrixRoutes() {}

    /**
     * The writes whose second try changes nothing more: the same event under its transaction id, a
     * value set to what it already is, or a membership that already holds. Any other write is sent
     * once.
     */
    private static final Set<Route> REPEATABLE_WRITES =
            Set.of(
                    SEND,
                    SET_STATE,
                    SET_DISPLAY_NAME,
                    SET_ACCOUNT_DATA,
                    SET_USER,
                    JOIN,
                    LEAVE,
                    RECEIPT);

    /** Whether asking it a second time is as good as once. */
    static boolean repeatable(final Route route) {
        return route.method().equals("GET") || REPEATABLE_WRITES.contains(route);
    }

    private static Route get(final String template) {
        return new Route(TARGET, "GET", template);
    }

    private static Route post(final String template) {
        return new Route(TARGET, "POST", template);
    }

    private static Route put(final String template) {
        return new Route(TARGET, "PUT", template);
    }
}
