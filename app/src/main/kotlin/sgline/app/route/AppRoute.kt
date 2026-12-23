package sgline.app.route

internal enum class AppRoute { Shelf, Courses, Search, Settings, Editor }

/** Only commands from the tool strip and radial menu use wire names. */
internal enum class EditorPanel {
    None, Menu, Pages, Outline, Books, Find, Qa, More, Insert, AskOptions,
    Formula, Convert, Text, Title, Pin, FillAnswer, EditObject, CustomLibrary,
    Width, Rewind, Transfer, Sync, Disk, DiskMenu, Correct;

    companion object {
        private val commands = entries.filterNot { it == None }.associateBy { it.name.replaceFirstChar(Char::lowercaseChar) }
        fun forCommand(key: String): EditorPanel? = commands[key]
    }
}
