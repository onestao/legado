package io.legado.app.help.update

enum class AppVariant {
    OFFICIAL,
    BETA_RELEASEA,
    BETA_RELEASES,
    BETA_RELEASE,
    UNKNOWN;

    fun isBeta(): Boolean = this == BETA_RELEASE || this == BETA_RELEASEA
}
