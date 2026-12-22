package sgline.app.custom

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ

private const val FILE_PREFIX = "component-"
private const val FILE_EXTENSION = ".json"
private val libraryName = Regex("[\\p{L}\\p{N}_-]{1,64}")
private val libraryLock = Any()

internal class ComponentLibrary(private val root: File) {
    fun save(definition: ComponentDefinition): String = synchronized(libraryLock) {
        val title = definition.title.replace(Regex("[^\\p{L}\\p{N}_-]+"), "-").take(48).trim('-', '_')
        val base = title.takeIf(libraryName::matches)?.takeUnless { it.equals("counter", ignoreCase = true) } ?: "元件"
        Files.createDirectories(root.toPath())
        var name = base
        var suffix = 2
        while (Files.exists(file(name).toPath(), NOFOLLOW_LINKS)) name = "$base-${suffix++}"

        val bytes = definition.encode().encodeToByteArray()
        require(bytes.size <= MAX_COMPONENT_BYTES)
        val staged = File.createTempFile(".component-", ".tmp", root)
        try {
            staged.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(staged.toPath(), file(name).toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staged.toPath())
        }
        name
    }

    fun list(): List<String> = root.listFiles().orEmpty().mapNotNull { entry ->
        if (!entry.name.startsWith(FILE_PREFIX) || !entry.name.endsWith(FILE_EXTENSION)) return@mapNotNull null
        if (!Files.isRegularFile(entry.toPath(), NOFOLLOW_LINKS)) return@mapNotNull null
        entry.name.removePrefix(FILE_PREFIX).removeSuffix(FILE_EXTENSION).takeIf(libraryName::matches)
    }.sorted()

    fun read(name: String): ComponentDefinition {
        val path = file(name).toPath()
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "找不到元件 $name" }
        val content = Channels.newInputStream(Files.newByteChannel(path, READ, NOFOLLOW_LINKS)).use { input ->
            val data = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val size = input.read(chunk)
                if (size < 0) break
                require(data.size() + size <= MAX_COMPONENT_BYTES) { "元件檔案過大" }
                data.write(chunk, 0, size)
            }
            data.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        return ComponentDefinition.read(componentObject(content))
    }

    private fun file(name: String): File {
        require(libraryName.matches(name)) { "元件名稱無效" }
        return File(root, "$FILE_PREFIX$name$FILE_EXTENSION")
    }
}
