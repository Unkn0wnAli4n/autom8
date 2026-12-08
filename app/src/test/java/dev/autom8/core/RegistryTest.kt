package dev.autom8.core

import org.junit.Assert.*
import org.junit.Test

class RegistryTest {
    private fun registry()=Registry.builtins()
    private fun sym(path: String)=mapOf("__symbol" to path)
    private fun rejects(message: String,block: ()->Unit) {try {block();fail("Expected rejection")} catch(e: IllegalArgumentException) {assertTrue(e.message.orEmpty(),e.message.orEmpty().contains(message))}}
    @Test fun symbolsRoundTripThroughAliases() {val r=registry();r.register(Symbol("apps.Browser","browser.pkg","Browser",aliases=listOf("apps.Web")));assertSame(r.symbol("apps.Browser"),r.symbol("apps.Web"))}
    @Test fun duplicateRegistrationFails() {val r=registry();rejects("Duplicate") {r.register(Symbol("http.Method.GET","get","Duplicate"))}}
    @Test fun aliasCollisionFails() {val r=registry();rejects("Alias") {r.register(Symbol("apps.X","x","x",aliases=listOf("http.Method.GET")))}}
    @Test fun symbolsMustUseValidLuaIdentifiers() {rejects("Invalid") {registry().register(Symbol("apps.Bad name","x","x"))}}
    @Test fun grantIsEnforcedBeforeExecution() {rejects("Permission required") {registry().validate("http.request",mapOf("url" to "https://example.com"))}}
    @Test fun properTypedOptionIsAccepted() {registry().validate("http.request",mapOf("url" to "https://example.com","method" to sym("http.Method.GET")),setOf("network"))}
    @Test fun arbitraryStringsCannotImpersonateEnums() {rejects("expects symbol") {registry().validate("http.request",mapOf("method" to "GET"),setOf("network"))}}
    @Test fun crossNamespaceEnumRejected() {rejects("expects symbol") {registry().validate("http.request",mapOf("method" to sym("log.Level.Info")),setOf("network"))}}
    @Test fun missingRequiredArgumentRejected() {rejects("Missing required") {registry().validate("notifications.post",emptyMap(),setOf("notifications"))}}
    @Test fun incorrectArgumentTypeRejected() {rejects("expects string") {registry().validate("storage.get",mapOf("key" to 2))}}
    @Test fun unknownArgumentRejected() {rejects("Unknown parameter") {registry().validate("device.battery",mapOf("imaginary" to true))}}
    @Test fun unavailableApplicationRejected() {val r=registry();r.register(Symbol("apps.Missing","missing","Missing",false));rejects("Unavailable") {r.validate("apps.launch",mapOf("app" to sym("apps.Missing")),setOf("launch"))}}
    @Test fun completionIsContextual() {val c=registry().complete("http.M");assertEquals(listOf("http.Method"),c.map {it.text})}
    @Test fun expectedTypeCompletionFiltersOtherNamespaces() {assertTrue(registry().complete("","symbol:http.Method").all {it.text.startsWith("http.Method.")})}
    @Test fun expectedEventTypeDetected() {assertEquals("symbol:events.types",Diagnostics(registry()).expected("events.on("))}
    @Test fun expectedOptionsTypeDetected() {assertEquals("symbol:http.Method",Diagnostics(registry()).expected("http.request({ method = "))}
    @Test fun unknownFunctionDiagnosed() {assertTrue(Diagnostics(registry()).check("device.imaginary()").any {it.message.contains("Unknown")})}
    @Test fun invalidEnumDiagnosed() {assertTrue(Diagnostics(registry()).check("http.request({method = http.Method.NOPE})").any {it.message.contains("Unknown")})}
    @Test fun missingFieldDiagnosed() {assertTrue(Diagnostics(registry()).check("notifications.post({title = 'Hello'})").any {it.message.contains("message")})}
    @Test fun quotedExamplesAreNotMistakenForCalls() {assertTrue(Diagnostics(registry()).check("log.info('device.imaginary()') -- http.Method.NOPE").isEmpty())}
    @Test fun allFunctionsHaveDocumentation() {assertTrue(registry().capabilities().all {it.description.isNotBlank() && it.parameters.all {p->p.description.isNotBlank()}})}
    @Test fun crossNamespaceFieldDiagnosed() {assertTrue(Diagnostics(registry()).check("http.request({method = notifications.Priority.High})").any {it.message.contains("expects")})}
}
