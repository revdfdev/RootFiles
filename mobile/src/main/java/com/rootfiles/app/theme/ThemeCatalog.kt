// Generated theme list, including the mkodekar Originals collection.
package com.rootfiles.app.theme

import com.rootfiles.app.R

data class ThemeInfo(
    val id: String,
    val name: String,
    val group: String,
    val isDark: Boolean,
    val style: Int,
    val surface: Int,
    val canvas: Int,
    val primary: Int,
    val secondary: Int,
    val accent: Int,
    val content: Int,
)

object ThemeCatalog {
    const val SYSTEM = "system"
    const val LIGHT_DEFAULT = "mk-cyan-daylight"
    const val DARK_DEFAULT = "mk-cyan-night"

    val all: List<ThemeInfo> = listOf(
        ThemeInfo("mk-cyan-night", "Cyan Night", "mkodekar Originals", true, R.style.Theme_RootFiles_MkCyanNight, 0xFF101822.toInt(), 0xFF0A1018.toInt(), 0xFF22D3EE.toInt(), 0xFF38BDF8.toInt(), 0xFFA5F3FC.toInt(), 0xFFE0EEF8.toInt()),
        ThemeInfo("mk-paranoid-black", "Paranoid Black", "mkodekar Originals", true, R.style.Theme_RootFiles_MkParanoidBlack, 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF00E5FF.toInt(), 0xFF18FFFF.toInt(), 0xFF80F4FF.toInt(), 0xFFE8FBFF.toInt()),
        ThemeInfo("mk-holo-blue", "Holo Blue", "mkodekar Originals", true, R.style.Theme_RootFiles_MkHoloBlue, 0xFF1D2125.toInt(), 0xFF121417.toInt(), 0xFF33B5E5.toInt(), 0xFF00D2FF.toInt(), 0xFF8ADCF5.toInt(), 0xFFE9EEF1.toInt()),
        ThemeInfo("mk-cyan-circuit", "Cyan Circuit", "mkodekar Originals", true, R.style.Theme_RootFiles_MkCyanCircuit, 0xFF0C1020.toInt(), 0xFF070A15.toInt(), 0xFF00F0FF.toInt(), 0xFFFF3DCB.toInt(), 0xFF7DF9FF.toInt(), 0xFFDDF7FF.toInt()),
        ThemeInfo("mk-cyan-daylight", "Cyan Daylight", "mkodekar Originals", false, R.style.Theme_RootFiles_MkCyanDaylight, 0xFFFFFFFF.toInt(), 0xFFF0F8FD.toInt(), 0xFF008DC4.toInt(), 0xFF00B8E6.toInt(), 0xFF2563EB.toInt(), 0xFF0B2336.toInt()),
        ThemeInfo("mk-ice", "Ice", "mkodekar Originals", false, R.style.Theme_RootFiles_MkIce, 0xFFF8FDFF.toInt(), 0xFFE3F6FC.toInt(), 0xFF0086B8.toInt(), 0xFF22CCEE.toInt(), 0xFF6D4AFF.toInt(), 0xFF0A2A38.toInt()),
        ThemeInfo("modern-light", "Modern Light", "Light Themes", false, R.style.Theme_RootFiles_ModernLight, 0xFFFFFFFF.toInt(), 0xFFF7FAF9.toInt(), 0xFFF03A47.toInt(), 0xFF1F01B9.toInt(), 0xFF00AFB5.toInt(), 0xFF363636.toInt()),
        ThemeInfo("solarized-light", "Solarized Light", "Light Themes", false, R.style.Theme_RootFiles_SolarizedLight, 0xFFFDF6E3.toInt(), 0xFFEEE8D5.toInt(), 0xFF268BD2.toInt(), 0xFF2AA198.toInt(), 0xFFD33682.toInt(), 0xFF657B83.toInt()),
        ThemeInfo("paper", "Paper", "Light Themes", false, R.style.Theme_RootFiles_Paper, 0xFFFDFBF7.toInt(), 0xFFF6F1E9.toInt(), 0xFFB45309.toInt(), 0xFF6B7F5B.toInt(), 0xFF6B7F5B.toInt(), 0xFF2B2620.toInt()),
        ThemeInfo("modern-dark", "Modern Dark", "Dark Themes", true, R.style.Theme_RootFiles_ModernDark, 0xFF18181B.toInt(), 0xFF27272A.toInt(), 0xFFF03A47.toInt(), 0xFF543CF7.toInt(), 0xFF00AFB5.toInt(), 0xFFF8FAFC.toInt()),
        ThemeInfo("solarized-dark", "Solarized Dark", "Dark Themes", true, R.style.Theme_RootFiles_SolarizedDark, 0xFF002B36.toInt(), 0xFF073642.toInt(), 0xFF268BD2.toInt(), 0xFF2AA198.toInt(), 0xFFD33682.toInt(), 0xFF839496.toInt()),
        ThemeInfo("midnight-rose", "Midnight Rose", "Dark Themes", true, R.style.Theme_RootFiles_MidnightRose, 0xFF1A1523.toInt(), 0xFF231D2F.toInt(), 0xFFFF7EB6.toInt(), 0xFFBE95FF.toInt(), 0xFF33B1FF.toInt(), 0xFFE0D4EB.toInt()),
        ThemeInfo("charcoal", "Charcoal", "Dark Themes", true, R.style.Theme_RootFiles_Charcoal, 0xFF121110.toInt(), 0xFF1A1817.toInt(), 0xFFC65A1E.toInt(), 0xFF8A7352.toInt(), 0xFF5F6B74.toInt(), 0xFFE6DFD4.toInt()),
        ThemeInfo("terminal", "Terminal", "Dark Themes", true, R.style.Theme_RootFiles_Terminal, 0xFF0A0E0A.toInt(), 0xFF0D130D.toInt(), 0xFF39FF14.toInt(), 0xFF00FFFF.toInt(), 0xFFFF8800.toInt(), 0xFF39FF14.toInt()),
        ThemeInfo("neo-brutalism", "Neo Brutalism", "Design Standards & Morphism", false, R.style.Theme_RootFiles_NeoBrutalism, 0xFFFFFDF0.toInt(), 0xFFFCF4E9.toInt(), 0xFFF03C0F.toInt(), 0xFF9E2E57.toInt(), 0xFF0D8C8C.toInt(), 0xFF111312.toInt()),
        ThemeInfo("neu", "Neu", "Design Standards & Morphism", true, R.style.Theme_RootFiles_Neu, 0xFF2F3440.toInt(), 0xFF2A2F3A.toInt(), 0xFF22D3EE.toInt(), 0xFF60A5FA.toInt(), 0xFF6EE7F9.toInt(), 0xFFEDF1F8.toInt()),
        ThemeInfo("glass-light", "Glass Light", "Design Standards & Morphism", false, R.style.Theme_RootFiles_GlassLight, 0xFFFFFFFF.toInt(), 0xFFF5F7F8.toInt(), 0xFF007AFF.toInt(), 0xFFAF52DE.toInt(), 0xFFFF375F.toInt(), 0xFF1D1D1F.toInt()),
        ThemeInfo("glass-dark", "Glass Dark", "Design Standards & Morphism", true, R.style.Theme_RootFiles_GlassDark, 0xFF1E1E1E.toInt(), 0xFF2A2A2A.toInt(), 0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF375F.toInt(), 0xFFF5F5F7.toInt()),
        ThemeInfo("aubergine-light", "Aubergine Light", "Brands & Ecosystem", false, R.style.Theme_RootFiles_AubergineLight, 0xFFF7F7F7.toInt(), 0xFFFFFFFF.toInt(), 0xFFE95420.toInt(), 0xFFEDE6EB.toInt(), 0xFF5E2750.toInt(), 0xFF333333.toInt()),
        ThemeInfo("aubergine-dark", "Aubergine Dark", "Brands & Ecosystem", true, R.style.Theme_RootFiles_AubergineDark, 0xFF1E1E1E.toInt(), 0xFF2C001E.toInt(), 0xFFE95420.toInt(), 0xFF382233.toInt(), 0xFFE95420.toInt(), 0xFFDFDBD2.toInt()),
        ThemeInfo("one-dark-pro", "One Dark Pro", "Brands & Ecosystem", true, R.style.Theme_RootFiles_OneDarkPro, 0xFF282C34.toInt(), 0xFF21252B.toInt(), 0xFF61AFEF.toInt(), 0xFF98C379.toInt(), 0xFFC678DD.toInt(), 0xFFABB2BF.toInt()),
        ThemeInfo("one-light-pro", "One Light Pro", "Brands & Ecosystem", false, R.style.Theme_RootFiles_OneLightPro, 0xFFFAFAFA.toInt(), 0xFFF0F0F0.toInt(), 0xFF4078F2.toInt(), 0xFF50A14F.toInt(), 0xFFA626A4.toInt(), 0xFF383A42.toInt()),
        ThemeInfo("monokai", "Monokai", "Brands & Ecosystem", true, R.style.Theme_RootFiles_Monokai, 0xFF272822.toInt(), 0xFF1E1F1C.toInt(), 0xFFF92672.toInt(), 0xFFAE81FF.toInt(), 0xFFA6E22E.toInt(), 0xFFF8F8F2.toInt()),
        ThemeInfo("dracula", "Dracula", "Brands & Ecosystem", true, R.style.Theme_RootFiles_Dracula, 0xFF282A36.toInt(), 0xFF21222C.toInt(), 0xFFFF79C6.toInt(), 0xFFBD93F9.toInt(), 0xFFFFB86C.toInt(), 0xFFF8F8F2.toInt()),
        ThemeInfo("abyssal-monarch", "Abyssal Monarch", "Atmospheric & Signature", true, R.style.Theme_RootFiles_AbyssalMonarch, 0xFF030712.toInt(), 0xFF060D1F.toInt(), 0xFFC084FC.toInt(), 0xFF9333EA.toInt(), 0xFFD8B4FE.toInt(), 0xFFFAF5FF.toInt()),
        ThemeInfo("desert-alchemy", "Desert Alchemy", "Atmospheric & Signature", true, R.style.Theme_RootFiles_DesertAlchemy, 0xFF030A05.toInt(), 0xFF06150B.toInt(), 0xFF10B981.toInt(), 0xFF059669.toInt(), 0xFFF59E0B.toInt(), 0xFFFFFFFF.toInt()),
    )

    fun byId(id: String): ThemeInfo? = all.firstOrNull { it.id == id }
}
