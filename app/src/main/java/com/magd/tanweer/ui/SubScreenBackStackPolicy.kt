package com.magd.tanweer.ui

/**
 * Pure back-stack policy for all [SubScreen] destinations inside [TanweerViewModel].
 *
 * Ensures that entering any section from [SubScreen.EXTRA_SECTIONS_HUB] (including Library,
 * Schedule, Profile, Settings, Private Chats, Groups, Simulations, Dashboards, Version Check, etc.)
 * or nesting between secondary screens (e.g. Settings -> About -> Privacy -> Bug Report)
 * returns step-by-step to the caller instead of jumping straight to the root tab.
 */
object SubScreenBackStackPolicy {
    fun shouldRecordTransition(
        openedScreen: SubScreen,
        originSubScreen: SubScreen
    ): Boolean {
        if (openedScreen == originSubScreen) return false
        if (openedScreen == SubScreen.NONE || openedScreen == SubScreen.EXTRA_SECTIONS_HUB) return false
        if (originSubScreen == SubScreen.PDF_VIEWER || openedScreen == SubScreen.PDF_VIEWER) return false
        return true
    }

    fun shouldClearOnTarget(screen: SubScreen): Boolean =
        screen == SubScreen.NONE || screen == SubScreen.EXTRA_SECTIONS_HUB

    fun createReturnDestination(
        openedScreen: SubScreen,
        originSubScreen: SubScreen,
        currentTab: NavigationTab,
        selectedGroupId: String,
        knowledgeBaseSubjectId: String?
    ): SectionNavigationReturnDestination? {
        if (!shouldRecordTransition(openedScreen, originSubScreen)) return null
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
                it.originSubScreen != currentScreen &&
                it.originSubScreen != SubScreen.PDF_VIEWER &&
                currentScreen != SubScreen.PDF_VIEWER
        }
    }
}
