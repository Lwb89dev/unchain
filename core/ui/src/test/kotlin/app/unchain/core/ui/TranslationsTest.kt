package app.unchain.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Every shipped language has every string, with the same placeholders, and is offered to the system. */
class TranslationsTest {

    private val resources = File("src/main/res")
    private val placeholder = Regex("%\\d\\$[sd]")

    private class Strings(val texts: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    private fun read(folder: File): Strings {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(folder, "strings.xml"))
        fun elements(parent: Element, tag: String): List<Element> {
            val nodes = parent.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }
        val root = document.documentElement
        return Strings(
            elements(root, "string")
                .filterNot { it.getAttribute("translatable") == "false" }
                .associate { it.getAttribute("name") to it.textContent },
            elements(root, "plurals").associate { plural ->
                plural.getAttribute("name") to
                    elements(plural, "item").associate { it.getAttribute("quantity") to it.textContent }
            },
        )
    }

    private val translations: List<File> =
        resources.listFiles { file -> file.name.startsWith("values-") && File(file, "strings.xml").isFile }!!.sorted()

    /** `values-de` is `de`, `values-b+zh+Hans` is `zh-Hans`. */
    private fun tag(folder: File) = folder.name.removePrefix("values-").removePrefix("b+").replace('+', '-')

    @Test
    fun everyLanguageIsComplete() {
        val english = read(File(resources, "values"))
        val problems = translations.flatMap { folder ->
            val other = read(folder)
            val missing = (english.texts.keys - other.texts.keys) + (english.plurals.keys - other.plurals.keys)
            val unknown = (other.texts.keys - english.texts.keys) + (other.plurals.keys - english.plurals.keys)
            val broken = other.texts.filter { (name, text) ->
                val expected = english.texts[name] ?: return@filter false
                placeholder.findAll(text).map { it.value }.sorted().toList() !=
                    placeholder.findAll(expected).map { it.value }.sorted().toList()
            }.keys
            val noFallback = other.plurals.filterValues { "other" !in it }.keys
            listOfNotNull(
                "missing $missing".takeIf { missing.isNotEmpty() },
                "unknown $unknown".takeIf { unknown.isNotEmpty() },
                "placeholders differ in $broken".takeIf { broken.isNotEmpty() },
                "no \"other\" form in $noFallback".takeIf { noFallback.isNotEmpty() },
            ).map { "${folder.name}: $it" }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun theSystemAndTheAppOfferExactlyTheShippedLanguages() {
        val config = File("../../app/src/main/res/xml/locales_config.xml").readText()
        val declared = Regex("android:name=\"([^\"]+)\"").findAll(config).map { it.groupValues[1] }.toSet()
        assertEquals(translations.map(::tag).toSet() + "en", declared)
        assertEquals(declared, AppLanguages.toSet())
    }
}
