package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import org.junit.jupiter.api.Test;

/**
 * Harm guarded: a key renamed, dropped or moved in the line Porelo keeps of a lifecycle verb loses
 * a task's token or address, or a person's login. Each answer shape is written as its contract has
 * it, key for key and in order.
 */
class LifecycleWrittenTest {

    private static SequencedMap<String, String> secrets() {
        final SequencedMap<String, String> secrets = new LinkedHashMap<>();
        secrets.put("PORELO_MATRIX_HOMESERVER", "http://127.0.0.1:8008");
        secrets.put("PORELO_MATRIX_ACCESS_TOKEN", "relay-token");
        return secrets;
    }

    private static final String SECRETS =
            "{\"PORELO_MATRIX_HOMESERVER\":\"http://127.0.0.1:8008\","
                    + "\"PORELO_MATRIX_ACCESS_TOKEN\":\"relay-token\"}";

    private static final SetupService.CentralAccount CENTRAL =
            new SetupService.CentralAccount("admin-token", "machine-secret", "ann");

    private static final String CENTRAL_ACCOUNT =
            "{\"PORELO_MATRIX_ADMIN_TOKEN\":\"admin-token\","
                    + "\"PORELO_MATRIX_MACHINE_SECRET\":\"machine-secret\","
                    + "\"PORELO_MATRIX_LOGIN\":\"ann\"}";

    @Test
    void aLocalSetupKeepsTheAdministratorsTokenTheSecretsTheRoomAndWhatItReaches() {
        assertThat(
                        Lifecycle.written(
                                new SetupService.Answer.Local(
                                        "admin-token", secrets(), "!room:s", "127.0.0.1:8008")))
                .as("a local setup's answer")
                .isEqualTo(
                        "{\"account\":{\"PORELO_MATRIX_ADMIN_TOKEN\":\"admin-token\"},"
                                + "\"secrets\":"
                                + SECRETS
                                + ",\"conversation\":\"!room:s\",\"reaches\":[\"127.0.0.1:8008\"]}");
    }

    @Test
    void anAdmittedCentralSetupKeepsTheLoginsAccountAndSaysItIsAdmitted() {
        assertThat(
                        Lifecycle.written(
                                new SetupService.Answer.Admitted(
                                        CENTRAL, secrets(), "!room:s", "m.example:443", "ann")))
                .as("an admitted central setup's answer")
                .isEqualTo(
                        "{\"account\":"
                                + CENTRAL_ACCOUNT
                                + ",\"secrets\":"
                                + SECRETS
                                + ",\"conversation\":\"!room:s\",\"reaches\":[\"m.example:443\"],"
                                + "\"login\":\"ann\",\"admitted\":true}");
    }

    @Test
    void aCentralSetupNotYetAdmittedKeepsTheAccountAndNamesWhomToLetIn() {
        assertThat(
                        Lifecycle.written(
                                new SetupService.Answer.NotAdmitted(
                                        CENTRAL,
                                        "ann",
                                        "@porelo.ann:m.example",
                                        "#room:m.example")))
                .as("a central setup's answer before it is let in")
                .isEqualTo(
                        "{\"account\":"
                                + CENTRAL_ACCOUNT
                                + ",\"login\":\"ann\",\"address\":\"@porelo.ann:m.example\","
                                + "\"room\":\"#room:m.example\",\"admitted\":false}");
    }

    @Test
    void anEnrolledTaskKeepsItsSecretsAndAddressAndLeavesOnlyOnACentralHomeserver() {
        assertThat(
                        List.of(
                                Lifecycle.written(
                                        new EnrollService.Answer(secrets(), "@t:s", false)),
                                Lifecycle.written(
                                        new EnrollService.Answer(secrets(), "@t.ann:s", true))))
                .as("a local and a central enroll's answer")
                .containsExactly(
                        "{\"secrets\":" + SECRETS + ",\"address\":\"@t:s\"}",
                        "{\"secrets\":" + SECRETS + ",\"address\":\"@t.ann:s\",\"leaves\":true}");
    }

    @Test
    void aRetiredTaskKeepsNothing() {
        assertThat(Lifecycle.written(new RetireService.Answer()))
                .as("a retire's answer")
                .isEqualTo("{}");
    }

    @Test
    void aJoinWithATokenKeepsTheTokenBesideTheUserAndRoom() {
        assertThat(Lifecycle.written(new JoinService.Answer.Token("@ann:s", "!room:s", "tok")))
                .as("a join --token's answer")
                .isEqualTo(
                        "{\"login\":{\"user\":\"@ann:s\",\"room\":\"!room:s\"},"
                                + "\"secrets\":{\"PORELO_MATRIX_ACCESS_TOKEN\":\"tok\"}}");
    }

    @Test
    void aJoinWithAPasswordNamesThePortOnlyOnLoopback() {
        final JoinService.Where loopback =
                JoinService.Where.of(URI.create("http://127.0.0.1:8008"));
        final JoinService.Where elsewhere = JoinService.Where.of(URI.create("https://m.example"));
        assertThat(
                        List.of(
                                Lifecycle.written(
                                        new JoinService.Answer.Password(
                                                loopback, "@ann:s", "#r:s", "pw", "shown once")),
                                Lifecycle.written(
                                        new JoinService.Answer.Password(
                                                elsewhere, "@ann:s", "#r:s", "pw", "shown once"))))
                .as("a join's answer on loopback and elsewhere")
                .containsExactly(
                        "{\"login\":{\"homeserver\":\"http://127.0.0.1:8008\",\"user\":\"@ann:s\","
                                + "\"room\":\"#r:s\",\"password\":\"pw\",\"loopback\":\"true\","
                                + "\"port\":\"8008\"},\"shown\":\"shown once\"}",
                        "{\"login\":{\"homeserver\":\"https://m.example\",\"user\":\"@ann:s\","
                                + "\"room\":\"#r:s\",\"password\":\"pw\",\"loopback\":\"false\"},"
                                + "\"shown\":\"shown once\"}");
    }

    @Test
    void aPersonInvitedKeepsTheirAccountAndGetsNoPassword() {
        assertThat(
                        Lifecycle.written(
                                new JoinService.Answer.Invited(
                                        JoinService.Where.of(URI.create("http://127.0.0.1:8008")),
                                        "@ann:s",
                                        "#r:s",
                                        "accept it")))
                .as("a join's answer for a person another room has")
                .isEqualTo(
                        "{\"login\":{\"homeserver\":\"http://127.0.0.1:8008\",\"user\":\"@ann:s\","
                                + "\"room\":\"#r:s\",\"loopback\":\"true\",\"port\":\"8008\"},"
                                + "\"invited\":true,\"shown\":\"accept it\"}");
    }

    @Test
    void aPartSaysWhetherTheAccountWasRemovedOrKept() {
        assertThat(
                        List.of(
                                Lifecycle.written(new PartService.Answer.Absent()),
                                Lifecycle.written(new PartService.Answer.Removed("@ann:s")),
                                Lifecycle.written(
                                        new PartService.Answer.Kept("@ann:s", "a member too"))))
                .as("a part's three answers")
                .containsExactly(
                        "{}",
                        "{\"removed\":\"@ann:s\"}",
                        "{\"kept\":\"@ann:s\",\"why\":\"a member too\"}");
    }

    @Test
    void aClearListsWhatWentAndWhatWasKeptWithWhy() {
        final ClearReport report = new ClearReport();
        report.removed("the room #r:s");
        report.kept("the account @ann:s", null);
        report.kept("the account @bob:s", "a member of #o:s too");
        assertThat(
                        List.of(
                                Lifecycle.written(new ClearReport().answer()),
                                Lifecycle.written(report.answer())))
                .as("an empty clear's and a clear's answer")
                .containsExactly(
                        "{\"removed\":[],\"kept\":[]}",
                        "{\"removed\":[\"the room #r:s\"],\"kept\":["
                                + "{\"what\":\"the account @ann:s\",\"why\":\"\"},"
                                + "{\"what\":\"the account @bob:s\",\"why\":\"a member of #o:s too\"}]}");
    }

    @Test
    void membersNameTheRoomOnceSetupMadeOneAndATaskOrLoginOnlyWhereKnown() {
        assertThat(
                        List.of(
                                Lifecycle.written(new MembersService.Answer(null, List.of())),
                                Lifecycle.written(
                                        new MembersService.Answer(
                                                "#r:s",
                                                List.of(
                                                        new MembersService.Row(
                                                                "@t.ann:s",
                                                                "T",
                                                                "join",
                                                                "task",
                                                                "t",
                                                                "ann"),
                                                        new MembersService.Row(
                                                                "@bob:s", "Bob", "invite", "person",
                                                                null, null))))))
                .as("members before setup and of a room")
                .containsExactly(
                        "{\"members\":[]}",
                        "{\"room\":\"#r:s\",\"members\":["
                                + "{\"id\":\"@t.ann:s\",\"shown\":\"T\",\"state\":\"join\","
                                + "\"kind\":\"task\",\"task\":\"t\",\"login\":\"ann\"},"
                                + "{\"id\":\"@bob:s\",\"shown\":\"Bob\",\"state\":\"invite\","
                                + "\"kind\":\"person\"}]}");
    }

    /** Harm guarded: a log line or a failure message that prints an answer shows its secrets. */
    @Test
    void noAnswerHoldingASecretShowsItWhenPrinted() {
        assertThat(
                        List.of(
                                new SetupService.Answer.Local("admin-token", secrets(), "!r", "x")
                                        .toString(),
                                new SetupService.Answer.Admitted(
                                                CENTRAL, secrets(), "!r", "x", "ann")
                                        .toString(),
                                new SetupService.Answer.NotAdmitted(CENTRAL, "ann", "@a", "#r")
                                        .toString(),
                                new EnrollService.Answer(secrets(), "@t:s", false).toString(),
                                new JoinService.Answer.Token("@ann:s", "!r", "tok").toString(),
                                new JoinService.Answer.Password(
                                                JoinService.Where.of(
                                                        URI.create("https://m.example")),
                                                "@ann:s",
                                                "#r",
                                                "pw",
                                                "password pw")
                                        .toString()))
                .as("printed answers")
                .noneMatch(
                        printed ->
                                printed.contains("admin-token")
                                        || printed.contains("machine-secret")
                                        || printed.contains("relay-token")
                                        || printed.contains("tok")
                                        || printed.contains("pw"));
    }
}
