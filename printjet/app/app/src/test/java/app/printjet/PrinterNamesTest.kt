package app.printjet

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.NamePrinterDialog
import app.printjet.ui.PrintersScreen
import app.printjet.widget.WidgetSnapshot
import app.printjet.widget.WidgetStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Names for printers: two of the same model, at home and at the office, must not mix. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrinterNamesTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val names = PrinterNames(app)
    private val model = "HP Smart Tank 580-590 series"

    /** The same model at the same address, as on two networks that both start at 192.168.1.2. */
    private fun printer(service: String, uuid: String? = null, transport: Transport = Transport.IPP) = DiscoveredPrinter(
        "192.168.1.6",
        listOf(Endpoint(transport, service, "192.168.1.6", 631, mapOf("ty" to model) + (uuid?.let { mapOf("UUID" to it) } ?: emptyMap())))
    )

    @Test
    fun twoOfTheSameModelAtTheSameAddressKeepTheirOwnNames() {
        val home = printer("$model [57D5B5]", "1c852a4d-b800-1f08-abcd-6c02e057d5b5")
        val office = printer("$model [A1B2C3]", "1c852a4d-b800-1f08-abcd-6c02e0a1b2c3")
        names.set(home, "Home")
        assertEquals("Home", names.of(home))
        assertNull("the office printer isn't called Home", names.of(office))
        names.set(office, "Office")
        assertEquals("Home", names.of(home))
        assertEquals("Office", names.of(office))
    }

    @Test
    fun theUuidDecidesWhenTheServiceNamesAreTheSameToo() {
        val home = printer("Canon G3010 series", "00000000-0000-1000-8000-0018fe111111")
        val office = printer("Canon G3010 series", "00000000-0000-1000-8000-0018fe222222")
        names.set(home, "Home")
        assertNull(names.of(office))
    }

    @Test
    fun withoutAUuidTheServiceNameIsUsed() {
        names.set(printer("Printer A"), "Home")
        assertEquals("Home", names.of(printer("Printer A")))
        // Named before the UUID was known, and found with it later.
        assertEquals("Home", names.of(printer("Printer A", "1c852a4d-b800-1f08-abcd-6c02e057d5b5")))
        assertNull(names.of(printer("Printer B")))
        assertEquals(listOf("name:X"), PrinterNames.ids(printer("X", "00000000-0000-0000-0000-000000000000").endpoints))
    }

    @Test
    fun aBlankNameOrThePrintersOwnGoesBackToTheModel() {
        val p = printer("A", "1c852a4d-b800-1f08-abcd-6c02e057d5b5")
        names.set(p, "  Home \n office ")
        assertEquals("Home office", names.of(p))
        names.set(p, "   ")
        assertNull(names.of(p))
        names.set(p, model)
        assertNull(names.of(p))
        names.set(p, "x".repeat(90))
        assertEquals(PrinterNames.MAX_LENGTH, names.of(p)!!.length)
    }

    @Test
    fun aNicknameIsShownWithTheModelUnderIt() {
        val p = printer("A").copy(nickname = "Home")
        assertEquals("Home", p.displayName)
        assertEquals("$model · 192.168.1.6", p.subtitle)
        assertEquals("the model is still known, for the ink-tank check", model, p.title)
        assertEquals("192.168.1.6", p.copy(nickname = null).subtitle)
    }

    @Test
    fun renamingChangesTheListTheWidgetAndTheShareMenuAndIsRemembered() {
        val vm = AppModel(app)
        assertNull(vm.discovery.addByAddress("192.168.1.6"))
        assertNull(vm.discovery.addByAddress("192.168.1.7"))
        val p = vm.discovery.printers.value.first { it.host == "192.168.1.6" }
        vm.choose(p)
        WidgetStore.update(app) { WidgetSnapshot.forPrinter(p, it) }

        vm.rename(p, "Home")
        assertEquals(listOf("192.168.1.7", "Home"), vm.discovery.printers.value.map { it.displayName })
        assertEquals("Home", vm.rememberedName)
        assertEquals("Home", WidgetStore.read(app).printerName)
        assertEquals("192.168.1.6", WidgetStore.read(app).printerModel)
        assertEquals("Print to Home", ShortcutManagerCompat.getDynamicShortcuts(app).single().longLabel.toString())

        assertEquals("192.168.1.6 · Added by IP", vm.discovery.printers.value.last().subtitle)
        // The next start of the app, and the system print menu, which has its own scan.
        assertEquals("Home", PrinterDiscovery(app).printers.value.first { it.host == "192.168.1.6" }.displayName)
        vm.rename(vm.discovery.printers.value.first { it.host == "192.168.1.6" }, "")
        assertEquals("192.168.1.6", vm.rememberedName)
    }

    @Test
    fun aNewNameDoesNotSwitchToAnotherPrinter() {
        val vm = AppModel(app)
        vm.discovery.addByAddress("192.168.1.6")
        vm.discovery.addByAddress("192.168.1.7")
        idle()
        // None chosen: the first is in use, and "Home" sorts after the other.
        assertEquals("192.168.1.6", vm.selected.value?.host)
        vm.rename(vm.selected.value!!, "Home")
        idle()
        assertEquals("192.168.1.7", vm.printers.value.first().host)
        assertEquals("192.168.1.6", vm.selected.value?.host)
        assertEquals("Home", vm.selected.value?.displayName)
    }

    private fun idle() = org.robolectric.shadows.ShadowLooper.idleMainLooper()

    @Test
    fun theWidgetNamesThePrinterThatAnswersNotTheOneItLastSaw() {
        val home = printer("A", "1c852a4d-b800-1f08-abcd-6c02e057d5b5").copy(nickname = "Home")
        val snap = WidgetSnapshot.fromJson(WidgetSnapshot.forPrinter(home, WidgetSnapshot()).toJson())
        assertEquals("Home", snap.printerName)
        assertEquals(model, snap.printerModel)
        fun facts(uuid: String?) = PrinterFacts("", "", null, model, "Idle", null, emptyList(), true, false, uuid = uuid)
        assertEquals("Home", snap.nowAnsweredBy(facts("1c852a4d-b800-1f08-abcd-6c02e057d5b5")) { "wrong" }.printerName)
        assertEquals("Home", snap.nowAnsweredBy(facts(null)) { "wrong" }.printerName)
        assertEquals("Office", snap.nowAnsweredBy(facts("other")) { if (it == "other") "Office" else null }.printerName)
        assertEquals(model, snap.nowAnsweredBy(facts("other")) { null }.printerName)
        // A snapshot saved by an older version has only a name, which was the model.
        assertEquals(model, WidgetSnapshot.fromJson("""{"key":"k","name":"$model"}""").printerModel)
    }

    @Test
    fun editNameInThePrintersDetailsRenamesIt() {
        val vm = AppModel(app)
        vm.discovery.addByAddress("192.168.1.6")
        compose.setContent { PrintersScreen(vm) }
        compose.onNodeWithText("192.168.1.6").performClick()
        // The test screen is short: the sheet's button is off it, so no tap at its place.
        compose.onNodeWithContentDescription("Edit name").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Name").performTextInput("Office")
        compose.onNodeWithText("Save").performClick()
        assertEquals("Office", vm.discovery.printers.value.single().displayName)
        // In the list and at the top of the details, which stay open.
        compose.onAllNodesWithText("Office").assertCountEquals(2)
    }

    @Test
    fun theDialogSavesTheName() {
        var saved: String? = null
        compose.setContent { NamePrinterDialog(printer("A"), onSave = { saved = it }) {} }
        compose.onNodeWithText("Name this printer").assertIsDisplayed()
        compose.onNodeWithText("Name").performTextInput("Office")
        compose.onNodeWithText("Save").performClick()
        assertEquals("Office", saved)
    }
}
