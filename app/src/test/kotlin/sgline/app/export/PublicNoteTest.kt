package sgline.app.export

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import sgline.app.library.Library
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Obj
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.store.PageLog

class PublicNoteTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun rebuildsCurrentPublicPagesAndReferencesOnlyUsedAssets() {
        val note = note()
        val original = File(note, "pages/001.sgp")
        val log = PageLog(original)
        val keptStroke = Stroke("S5", listOf(Pt(16f, 25f)), qa = "raw question id", line = "L1000002")
        val keptAnswer = obj("O6", "text", "public answer").copy(author = Author.AI, qa = "Q9", source = "private provenance")
        val keptImage = obj("I7", "image", "kept.png")
        val unsafeImage = obj("I8", "image", "../session.jsonl")
        log.append(Edit(put = listOf(obj("O1", "text", "deleted public draft"))))
        log.append(Edit(
            put = listOf(keptStroke, keptAnswer, keptImage, unsafeImage,
                obj("I9000001", "image", "back.png").copy(side = Side.BACK),
                obj("I9000002", "image", "temporary.png").copy(author = Author.AI, kept = false)),
            remove = listOf("O1"),
            answer = QA("Q9", "L1000002", "raw calls"),
        ))
        log.snapshot()
        val originalBytes = original.readBytes()
        File(note, "pages/003.sgp").writeBytes(byteArrayOf())
        File(note, "pages/001.png").writeText("private preview")
        File(note, "session.jsonl").writeText("raw calls")
        File(note, "note.md").writeText("stale private markdown")
        File(note, "numbers").writeText("10000000")
        for (name in listOf("kept.png", "back.png", "temporary.png", "unreferenced.png")) {
            File(note, "assets/$name").writeText(name)
        }

        val restoredRoot = temp.newFolder()
        val restoredNote = File(restoredRoot, note.name).apply { mkdir() }
        val public = stagePublicNote(note, restoredNote)
        val restoredAssets = File(restoredNote, "assets").apply { mkdir() }
        public.assets.forEach { it.copyTo(File(restoredAssets, it.name)) }
        assertEquals(note.name, public.id)
        assertEquals(listOf("001.sgp", "003.sgp"), public.pages.map { it.name })
        assertEquals(listOf("kept.png"), public.assets.map { it.name })
        assertEquals(setOf("note.json", "note.md", "numbers"), public.documents.map { it.name }.toSet())
        val publicLog = PageLog(public.pages.first())
        val publicPage = publicLog.readPage()
        assertEquals(listOf(keptStroke.copy(qa = ""), keptAnswer.copy(qa = "", source = ""),
            keptImage, unsafeImage.copy(body = "")), publicPage.items)
        assertTrue(publicPage.answers.isEmpty())
        assertEquals(1, publicLog.read().size)
        assertArrayEquals(originalBytes, original.readBytes())
        assertEquals("1000002", public.documents.first { it.name == "numbers" }.readText())

        val library = Library(restoredRoot)
        val restored = library.open(note.name)
        assertEquals(note.name, restored.id)
        assertEquals("Notebook", restored.title)
        assertEquals(3, restored.pages)
        assertEquals(1, library.current(note.name))
        assertEquals("", library.pinned(note.name))
        assertEquals("kept.png", library.asset(note.name, keptImage.body).readText())

        val metadata = JSONObject(public.documents.first { it.name == "note.json" }.readText())
        assertEquals(note.name, metadata.getString("id"))
        assertEquals("Notebook", metadata.getString("title"))
        assertEquals(3, metadata.getInt("pages"))
        assertFalse(metadata.has("pinned"))
        assertFalse(metadata.has("updated"))
        val markdown = public.documents.first { it.name == "note.md" }.readText()
        assertTrue(markdown.contains("public answer"))
        assertTrue(markdown.contains("## 第 3 页"))
        assertFalse(markdown.contains("raw calls"))
        assertFalse(markdown.contains("stale"))
        assertFalse(markdown.contains("back.png"))
    }

    @Test fun changesOnlyToPrivateDataLeavePublicFilesByteIdentical() {
        val note = note()
        val log = PageLog(File(note, "pages/001.sgp"))
        log.append(Edit(put = listOf(obj("O1", "text", "public text"))))
        val before = stagePublicNote(note, temp.newFolder())
        val back = obj("O1600000", "text", "new private draft").copy(side = Side.BACK)
        val temporary = obj("O1600001", "text", "new temporary answer").copy(author = Author.AI, kept = false)
        log.append(Edit(put = listOf(back, temporary), answer = QA("Q2", "L1", "private calls")))
        File(note, "note.json").writeText("""{"id":"${note.name}","title":"Notebook","pages":1,"updated":15,"pinned":"new private pin"}""")
        val after = stagePublicNote(note, temp.newFolder())

        (before.pages + before.documents).zip(after.pages + after.documents).forEach { (first, second) ->
            assertEquals(first.name, second.name)
            assertArrayEquals(first.readBytes(), second.readBytes())
        }
    }

    private fun note(): File = temp.newFolder("test-note").apply {
        File(this, "pages").mkdir()
        File(this, "assets").mkdir()
        File(this, "note.json").writeText("""{"id":"$name","title":"Notebook","pages":1,"pinned":"@asset:back.png"}""")
    }

    private fun obj(id: String, kind: String, body: String) = Obj(id, kind, Box(10f, 12f, 50f, 60f), body)
}
