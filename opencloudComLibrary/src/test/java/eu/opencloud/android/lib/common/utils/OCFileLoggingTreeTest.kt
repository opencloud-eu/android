package eu.opencloud.android.lib.common.utils

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OCFileLoggingTreeTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `tag has the file name and the line`() {
        val element = StackTraceElement("eu.opencloud.android.MainApp", "onCreate", "MainApp.kt", 42)

        assertEquals("(MainApp.kt:42)", createTag(element, newLogcat = true))
        assertEquals("(MainApp.kt:42) .onCreate()", createTag(element, newLogcat = false))
    }

    @Test
    fun `tag has the class name when R8 removed the file name`() {
        val element = StackTraceElement("wc.a", "o", null, 26)

        assertEquals("(wc.a:26)", createTag(element, newLogcat = true))
        assertEquals("(wc.a:26) a.o()", createTag(element, newLogcat = false))
    }

    @Test
    fun `tag has the class name when R8 replaced the file name with the mapping ID`() {
        val element = StackTraceElement("eu.opencloud.android.MainApp", "onCreate", "r8-map-id-2dca15a8", 42)

        assertEquals("(eu.opencloud.android.MainApp:42)", createTag(element, newLogcat = true))
        assertEquals("(eu.opencloud.android.MainApp:42) MainApp.onCreate()", createTag(element, newLogcat = false))
    }

    // createStackElementTag is protected
    private fun createTag(element: StackTraceElement, newLogcat: Boolean): Any? =
        OCFileLoggingTree::class.java.getDeclaredMethod("createStackElementTag", StackTraceElement::class.java)
            .apply { isAccessible = true }
            .invoke(OCFileLoggingTree(folder.root, filename = "test", newLogcat = newLogcat), element)
}
