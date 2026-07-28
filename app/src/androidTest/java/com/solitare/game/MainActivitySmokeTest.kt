package com.solitare.game

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class MainActivitySmokeTest {

    @get:Rule
    val rule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun launches_andShowsBoardControls() {
        rule.scenario.onActivity { activity ->
            assertNotNull(activity.findViewById(R.id.gameBoard))
            assertNotNull(activity.findViewById(R.id.btnNew))
            assertNotNull(activity.findViewById(R.id.btnAuto))
            assertNotNull(activity.findViewById(R.id.btnSpeed))
            assertNotNull(activity.findViewById(R.id.btnUndo))
            assertNotNull(activity.findViewById(R.id.timeValue))
            assertNotNull(activity.findViewById(R.id.scoreValue))
        }
    }
}
