package com.magd.tanweer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class SectionNavigationPolicyTest {
    @Test
    fun openingFromExtraSectionsHubReturnsToHubWithOriginalContext() {
        val origin = SectionNavigationPolicy.createReturnDestination(
            openedScreen = SubScreen.TIMELINE,
            originSubScreen = SubScreen.EXTRA_SECTIONS_HUB,
            currentTab = NavigationTab.MORE,
            selectedGroupId = "group-7",
            knowledgeBaseSubjectId = "subject-math"
        )

        assertNotNull(origin)
        assertEquals(
            origin,
            SectionNavigationPolicy.resolve(origin, SubScreen.TIMELINE)
        )
        assertEquals(SubScreen.EXTRA_SECTIONS_HUB, origin?.originSubScreen)
        assertEquals(NavigationTab.MORE, origin?.currentTab)
        assertEquals("group-7", origin?.selectedGroupId)
        assertEquals("subject-math", origin?.knowledgeBaseSubjectId)
    }

    @Test
    fun openingFromRootTabReturnsToTheSameTabInsteadOfTheHub() {
        val origin = SectionNavigationPolicy.createReturnDestination(
            openedScreen = SubScreen.WHAT_DID_I_MISS,
            originSubScreen = SubScreen.NONE,
            currentTab = NavigationTab.CALENDAR,
            selectedGroupId = "group-science",
            knowledgeBaseSubjectId = null
        )

        assertEquals(SubScreen.NONE, origin?.originSubScreen)
        assertEquals(NavigationTab.CALENDAR, origin?.currentTab)
        assertEquals("group-science", origin?.selectedGroupId)
    }

    @Test
    fun nestedSectionNavigationReturnsToThePreviousSection() {
        val origin = SectionNavigationPolicy.createReturnDestination(
            openedScreen = SubScreen.EVENTS,
            originSubScreen = SubScreen.WHAT_DID_I_MISS,
            currentTab = NavigationTab.TODAY,
            selectedGroupId = "group-9",
            knowledgeBaseSubjectId = "biology"
        )

        val resolved = SectionNavigationPolicy.resolve(origin, SubScreen.EVENTS)
        assertEquals(SubScreen.WHAT_DID_I_MISS, resolved?.originSubScreen)
    }

    @Test
    fun sameDestinationAndNonSectionTargetsDoNotCreateBackStackEntries() {
        assertNull(
            SectionNavigationPolicy.createReturnDestination(
                openedScreen = SubScreen.TIMELINE,
                originSubScreen = SubScreen.TIMELINE,
                currentTab = NavigationTab.TODAY,
                selectedGroupId = "group",
                knowledgeBaseSubjectId = null
            )
        )
        assertNull(
            SectionNavigationPolicy.createReturnDestination(
                openedScreen = SubScreen.PROFILE,
                originSubScreen = SubScreen.NONE,
                currentTab = NavigationTab.TODAY,
                selectedGroupId = "group",
                knowledgeBaseSubjectId = null
            )
        )
        assertNull(
            SectionNavigationPolicy.createReturnDestination(
                openedScreen = SubScreen.TIMELINE,
                originSubScreen = SubScreen.PDF_VIEWER,
                currentTab = NavigationTab.TODAY,
                selectedGroupId = "group",
                knowledgeBaseSubjectId = null
            )
        )
    }

    @Test
    fun mismatchedOrLoopingBackStackEntriesAreRejected() {
        val entry = SectionNavigationReturnDestination(
            openedScreen = SubScreen.ACADEMIC_HISTORY,
            originSubScreen = SubScreen.ACADEMIC_HISTORY,
            currentTab = NavigationTab.HOMEWORK,
            selectedGroupId = "",
            knowledgeBaseSubjectId = null
        )

        assertNull(SectionNavigationPolicy.resolve(entry, SubScreen.EVENTS))
        assertNull(SectionNavigationPolicy.resolve(entry, SubScreen.ACADEMIC_HISTORY))
    }

    @Test
    fun aboutAndPrivacyPagesPreserveNestedSettingsBackNavigation() {
        assertEquals(true, SectionNavigationPolicy.isManagedDestination(SubScreen.ABOUT))
        assertEquals(true, SectionNavigationPolicy.isManagedDestination(SubScreen.PRIVACY))

        val about = SectionNavigationPolicy.createReturnDestination(
            openedScreen = SubScreen.ABOUT,
            originSubScreen = SubScreen.SETTINGS,
            currentTab = NavigationTab.MORE,
            selectedGroupId = "group-a",
            knowledgeBaseSubjectId = null
        )
        val privacy = SectionNavigationPolicy.createReturnDestination(
            openedScreen = SubScreen.PRIVACY,
            originSubScreen = SubScreen.ABOUT,
            currentTab = NavigationTab.MORE,
            selectedGroupId = "group-a",
            knowledgeBaseSubjectId = null
        )

        assertEquals(SubScreen.ABOUT, SectionNavigationPolicy.resolve(privacy, SubScreen.PRIVACY)?.originSubScreen)
        assertEquals(SubScreen.SETTINGS, SectionNavigationPolicy.resolve(about, SubScreen.ABOUT)?.originSubScreen)
    }
}
