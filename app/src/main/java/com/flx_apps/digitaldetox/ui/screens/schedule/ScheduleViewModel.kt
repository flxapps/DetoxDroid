package com.flx_apps.digitaldetox.ui.screens.schedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import com.flx_apps.digitaldetox.feature_types.FeatureScheduleRule
import com.flx_apps.digitaldetox.feature_types.SupportsScheduleFeature
import com.flx_apps.digitaldetox.rules.RuleOwners
import com.flx_apps.digitaldetox.ui.screens.feature.FeatureViewModelFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.DayOfWeek
import java.time.LocalTime
import javax.inject.Inject

/**
 * The ID of a rule. The ID is generated as the hash code of the rule and has no meaning beyond
 * the scope of the schedule screen and view model (i.e. it is not stored in the data store).
 */
typealias ScheduleRuleId = Int

/**
 * In the ScheduleViewModel, a rule is represented by a pair of its ID and the rule itself. We need
 * the id in order to be able to edit and delete rules.
 *
 * @see ScheduleRuleId
 */
typealias ScheduleRuleItem = Pair<ScheduleRuleId, FeatureScheduleRule>

/**
 * The view model for the schedule screen. It contains the rules for when the group or feature
 * should be active or inactive (@see FeatureScheduleRule) and provides methods to add, edit and
 * delete rules. Whose schedule it is comes from the id the screen was opened with, see
 * [RuleOwners].
 */
@HiltViewModel
class ScheduleViewModel @Inject constructor(
    application: Application,
    savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {
    companion object : FeatureViewModelFactory() {
        /** The id of a rule that is being added and has no id of its own yet. */
        const val NEW_RULE_ID: ScheduleRuleId = -1

        /**
         * The times a new rule starts out with, and those an all-day rule gets when it stops
         * being one.
         */
        val NewRuleWindow: Pair<LocalTime, LocalTime> = LocalTime.of(9, 0) to LocalTime.of(17, 0)
    }

    /** The id of the group (or feature) whose schedule this is. */
    val ownerId: String = savedStateHandle["featureId"]!!

    private val scheduleFeature: SupportsScheduleFeature = RuleOwners.schedule(ownerId)!!

    /** Whether the owner is switched on, which is when the schedule is doing anything. */
    val isOwnerEnabled: Boolean get() = RuleOwners.isEnabled(ownerId)

    private val _rules =
        MutableStateFlow(scheduleFeature.scheduleRules.associateBy { featureScheduleRule ->
            featureScheduleRule.hashCode()
        })
    val rules: StateFlow<Map<ScheduleRuleId, FeatureScheduleRule>> = _rules

    private val _dialogRule = MutableStateFlow<ScheduleRuleItem?>(null)
    val dialogRule: SharedFlow<ScheduleRuleItem?> = _dialogRule

    /**
     * Shows the bottom sheet for adding/editing a rule.
     */
    fun showBottomSheet(
        rule: ScheduleRuleItem = NEW_RULE_ID to FeatureScheduleRule(
            listOf(), NewRuleWindow.first, NewRuleWindow.second
        )
    ) {
        _dialogRule.value = rule
    }

    /**
     * Updates the rule that is currently shown in the bottom sheet with the given values. The
     * handlers here do nothing once the sheet is on its way out: a second tap while it slides away
     * finds no rule any more.
     */
    fun updateBottomSheet(
        daysOfWeek: List<DayOfWeek>? = null, start: LocalTime? = null, end: LocalTime? = null
    ) {
        val (id, rule) = _dialogRule.value ?: return
        _dialogRule.value = id to rule.copyWith(daysOfWeek = daysOfWeek, start = start, end = end)
    }

    /**
     * Hides the bottom sheet.
     */
    fun hideBottomSheet() {
        _dialogRule.tryEmit(null)
    }

    /**
     * Saves the rule that is currently shown in the bottom sheet. If the rule has no ID yet, it is
     * a new rule and will be added to the list of rules. If it already has an ID, it is an existing
     * rule and will be updated.
     */
    fun onSaveClick() {
        val rule = _dialogRule.value ?: return
        if (rule.first == NEW_RULE_ID) {
            _rules.value = _rules.value + (rule.second.hashCode() to rule.second)
        } else {
            _rules.value = _rules.value + rule
        }
        scheduleFeature.scheduleRules = _rules.value.values.toSet()
        hideBottomSheet()
        RuleOwners.onChanged(ownerId)
    }

    /**
     * Deletes the rule that is currently shown in the bottom sheet.
     */
    fun onDeleteClick() {
        val ruleId = _dialogRule.value?.first ?: return
        _rules.value = _rules.value.filterKeys { it != ruleId }
        scheduleFeature.scheduleRules = _rules.value.values.toSet()
        hideBottomSheet()
        RuleOwners.onChanged(ownerId)
    }
}