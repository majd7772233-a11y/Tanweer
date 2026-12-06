package com.magd.tanweer.ui

/**
 * Captures the exact context that opened a section so Back can restore its caller,
 * rather than always routing every section through the extra-sections hub.
 */
data class SectionNavigationReturnDestination(
    val openedScreen: SubScreen,
    val originSubScreen: SubScreen,
    val currentTab: NavigationTab,
    val selectedGroupId: String,
    val knowledgeBaseSubjectId: String?
)

/** Only the section destinations that participate in origin-aware back navigation. */
object SectionNavigationPolicy {
    private val managedDestinations = setOf(
        SubScreen.TIMELINE,
        SubScreen.SEARCH,
        SubScreen.WHAT_DID_I_MISS,
        SubScreen.SUBJECT_KNOWLEDGE_BASE,
        SubScreen.ACADEMIC_HISTORY,
        SubScreen.EVENTS,
        SubScreen.ABOUT,
        SubScreen.PRIVACY
    )

    fun isManagedDestination(screen: SubScreen): Boolean = screen in managedDestinations

    fun createReturnDestination(
        openedScreen: SubScreen,
        originSubScreen: SubScreen,
        currentTab: NavigationTab,
        selectedGroupId: String,
        knowledgeBaseSubjectId: String?
    ): SectionNavigationReturnDestination? {
        if (!isManagedDestination(openedScreen)) return null
        if (openedScreen == originSubScreen) return null
        if (originSubScreen == SubScreen.PDF_VIEWER) return null

        return SectionNavigationReturnDestination(
            openedScreen = openedScreen,
            originSubScreen = originSubScreen,
            currentTab = currentTab,
            selectedGroupId = selectedGroupId,
            knowledgeBaseSubjectId = knowledgeBaseSubjectId
        )
    }

    fun resolve(
        candidate: SectionNavigationReturnDestination?,
        currentScreen: SubScreen
    ): SectionNavigationReturnDestination? {
        return candidate?.takeIf {
            it.openedScreen == currentScreen &&
                isManagedDestination(it.openedScreen) &&
                it.originSubScreen != currentScreen &&
                it.originSubScreen != SubScreen.PDF_VIEWER
        }
    }
}
