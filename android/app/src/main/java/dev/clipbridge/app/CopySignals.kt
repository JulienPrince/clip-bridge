package dev.clipbridge.app

/** Reconnaît, en français et en anglais, les indices d'une copie. Sans dépendance Android. */
object CopySignals {
    private val button = Regex("^(copier|copy)( .{0,30})?$", RegexOption.IGNORE_CASE)
    private val done = Regex("(^|\\W)(copiée?s?|copied)(\\W|$)", RegexOption.IGNORE_CASE)

    fun isCopyButton(label: CharSequence?) = label != null && label.length <= 40 && button.matches(label.trim())
    fun isConfirmation(text: CharSequence?) = text != null && text.length <= 80 && done.containsMatchIn(text)
}

/** Applis dont les copies ne partent jamais, sauf choix contraire dans les réglages. */
object Exclusions {
    private val sensitive = Regex(
        "bank|banque|wallet|pay|money|mvola|paisa|finance|bourso|revolut|binance|crypto|coin|password|authenticator|authy|" +
            "bitwarden|keepass|dashlane|lastpass|enpass|keeper|protonpass|proton\\.android\\.pass|credentialmanager", RegexOption.IGNORE_CASE)

    fun byDefault(packageName: String) = sensitive.containsMatchIn(packageName)
    fun isExcluded(packageName: String, added: Set<String>, removed: Set<String>) =
        packageName in added || (packageName !in removed && byDefault(packageName))
}
