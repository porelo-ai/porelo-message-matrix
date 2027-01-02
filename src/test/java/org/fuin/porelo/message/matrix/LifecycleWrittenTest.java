package org.fuin.porelo.message.matrix;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.messaging.transport.ClearAnswer;
import org.fuin.porelo.contracts.messaging.transport.CloseAnswer;
import org.fuin.porelo.contracts.messaging.transport.EnrollAnswer;
import org.fuin.porelo.contracts.messaging.transport.JoinAnswer;
import org.fuin.porelo.contracts.messaging.transport.MembersAnswer;
import org.fuin.porelo.contracts.messaging.transport.PartAnswer;
import org.fuin.porelo.contracts.messaging.transport.RetireAnswer;
import org.fuin.porelo.contracts.messaging.transport.SetupAnswer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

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

    private static final SetupService.LoginAccount ACCOUNT =
            new SetupService.LoginAccount("admin-token", "machine-secret", "ann");

    private static final String KEPT_ACCOUNT =
            "{\"PORELO_MATRIX_ADMIN_TOKEN\":\"admin-token\","
                    + "\"PORELO_MATRIX_MACHINE_SECRET\":\"machine-secret\","
                    + "\"PORELO_MATRIX_LOGIN\":\"ann\"}";

    @Test
    void anAdmittedSetupKeepsTheLoginsAccountAndSaysItIsAdmitted() {
        assertThat(
                        Lifecycle.written(
                                new SetupService.Answer.Admitted(
                                        ACCOUNT, secrets(), "!room:s", "m.example:443", "ann")))
                .as("an admitted setup's answer")
                .isEqualTo(
                        "{\"admitted\":true,\"account\":"
                                + KEPT_ACCOUNT
                                + ",\"secrets\":"
                                + SECRETS
                                + ",\"conversation\":\"!room:s\",\"reaches\":[\"m.example:443\"],"
                                + "\"login\":\"ann\"}");
    }

    @Test
    void aSetupNotYetAdmittedKeepsTheAccountAndNamesWhomToLetIn() {
        assertThat(
                        Lifecycle.written(
                                new SetupService.Answer.NotAdmitted(
                                        ACCOUNT,
                                        "ann",
                                        "@porelo.ann:m.example",
                                        "#room:m.example",
                                        null)))
                .as("a setup's answer before it is let in, with no refused")
                .isEqualTo(
                        "{\"admitted\":false,\"account\":"
                                + KEPT_ACCOUNT
                                + ",\"login\":\"ann\",\"address\":\"@porelo.ann:m.example\","
                                + "\"room\":\"#room:m.example\"}");
    }

    @Test
    void anEnrolledTaskKeepsItsSecretsAndAddressAndLeavesOnlyWhereSaid() {
        assertThat(
                        List.of(
                                Lifecycle.written(
                                        new EnrollService.Answer(secrets(), "@t:s", false)),
                                Lifecycle.written(
                                        new EnrollService.Answer(secrets(), "@t.ann:s", true))))
                .as("an enroll's answer without and with leaves")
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

    private static JoinService.Answer.Invited invited(final String homeserver) {
        return new JoinService.Answer.Invited(
                JoinService.Where.of(URI.create(homeserver)), "@ann:s", "#r:s", "accept it");
    }

    private static String joined(final String homeserver) {
        return Lifecycle.written(invited(homeserver));
    }

    @Test
    void aPersonInvitedKeepsWhereTheySignInAndGetsNoPassword() {
        assertThat(joined("http://127.0.0.1:8008"))
                .as("a join's answer on this machine's loopback")
                .isEqualTo(
                        "{\"where\":{\"homeserver\":\"http://127.0.0.1:8008\","
                                + "\"loopback\":true,\"port\":8008},"
                                + "\"user\":\"@ann:s\",\"room\":\"#r:s\",\"shown\":\"accept it\"}");
    }

    /** Harm guarded: Porelo refuses the port -1, so the person let in is never listed. */
    @Test
    void aLoopbackHomeserverThatNamesNoPortAnswersTheOneItListensOn() {
        assertThat(joined("http://localhost"))
                .as("a join's answer for a loopback name without a port")
                .contains(
                        "\"where\":{\"homeserver\":\"http://localhost\",\"loopback\":true,\"port\":80}");
    }

    @Test
    void aHomeserverBehindASocketIsNoLoopbackAndHasNoPort() {
        assertThat(joined("unix:/run/gate-sample/client.sock"))
                .as("a join's answer for the machine's gate")
                .contains(
                        "\"where\":{\"homeserver\":\"unix:/run/gate-sample/client.sock\","
                                + "\"loopback\":false}");
    }

    @Test
    void aPartSaysWhetherThePersonWasRemoved() {
        assertThat(
                        List.of(
                                Lifecycle.written(new PartService.Answer.Absent()),
                                Lifecycle.written(new PartService.Answer.Removed("@ann:s"))))
                .as("a part's two answers")
                .containsExactly("{}", "{\"removed\":\"@ann:s\"}");
    }

    @Test
    void aCloseNamesTheRoomItEnded() {
        assertThat(Lifecycle.written(new ConversationService.Closed("#porelo-demo+plan-a:s")))
                .as("a close's answer")
                .isEqualTo("{\"closed\":\"#porelo-demo+plan-a:s\"}");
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

    /** Every shape of every lifecycle verb's answer, with the record the contract has for it. */
    static Stream<Arguments> shapes() {
        final ClearReport report = new ClearReport();
        report.removed("the room #r:s");
        report.kept("the account @bob:s", "a member of #o:s too");
        return Stream.of(
                shape(admitted(), SetupAnswer::read),
                shape(notAdmitted(), SetupAnswer::read),
                shape(new EnrollService.Answer(secrets(), "@t:s", false), EnrollAnswer::read),
                shape(new EnrollService.Answer(secrets(), "@t:s", true), EnrollAnswer::read),
                shape(new RetireService.Answer(), RetireAnswer::read),
                shape(invited("http://127.0.0.1:8008"), JoinAnswer::read),
                shape(invited("unix:/run/gate-sample/client.sock"), JoinAnswer::read),
                shape(new PartService.Answer.Absent(), PartAnswer::read),
                shape(new PartService.Answer.Removed("@ann:s"), PartAnswer::read),
                shape(new ConversationService.Closed("#r:s"), CloseAnswer::read),
                shape(new ClearReport().answer(), ClearAnswer::read),
                shape(report.answer(), ClearAnswer::read),
                shape(new MembersService.Answer(null, List.of()), MembersAnswer::read),
                shape(
                        new MembersService.Answer(
                                "#r:s",
                                List.of(
                                        new MembersService.Row(
                                                "@t.ann:s", "T", "join", "task", "t", "ann"),
                                        new MembersService.Row(
                                                "@bob:s", "Bob", "invite", "person", null, null))),
                        MembersAnswer::read));
    }

    private static Arguments shape(
            final Lifecycle.Answer answer,
            final Function<Object, ? extends Reading<? extends WireRecord>> read) {
        return Arguments.of(answer, read);
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void everyShapeOfAnAnswerIsTheContracts(
            final Lifecycle.Answer answer,
            final Function<Object, ? extends Reading<? extends WireRecord>> read) {
        ContractForm.holds(Lifecycle.written(answer), read);
    }

    /** Harm guarded: a generated record in a log line or a failure message shows its tokens. */
    @Test
    void theContractsRecordsShowNoSecretWhenPrinted() {
        assertThat(
                        List.of(
                                SetupAnswer.read(Json.parse(Lifecycle.written(admitted())))
                                        .orThrow()
                                        .toString(),
                                EnrollAnswer.read(
                                                Json.parse(
                                                        Lifecycle.written(
                                                                new EnrollService.Answer(
                                                                        secrets(), "@t:s", true))))
                                        .orThrow()
                                        .toString()))
                .as("printed records")
                .noneMatch(
                        printed ->
                                printed.contains("admin-token")
                                        || printed.contains("machine-secret")
                                        || printed.contains("relay-token"));
    }

    private static SetupService.Answer.Admitted admitted() {
        return new SetupService.Answer.Admitted(
                ACCOUNT, secrets(), "!room:s", "m.example:443", "ann");
    }

    private static SetupService.Answer.NotAdmitted notAdmitted() {
        return new SetupService.Answer.NotAdmitted(
                ACCOUNT, "ann", "@porelo.ann:m.example", "#room:m.example", null);
    }

    /** Harm guarded: a log line or a failure message that prints an answer shows its secrets. */
    @Test
    void noAnswerHoldingASecretShowsItWhenPrinted() {
        assertThat(
                        List.of(
                                new SetupService.Answer.Admitted(
                                                ACCOUNT, secrets(), "!r", "x", "ann")
                                        .toString(),
                                new SetupService.Answer.NotAdmitted(
                                                ACCOUNT, "ann", "@a", "#r", null)
                                        .toString(),
                                new EnrollService.Answer(secrets(), "@t:s", false).toString()))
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
