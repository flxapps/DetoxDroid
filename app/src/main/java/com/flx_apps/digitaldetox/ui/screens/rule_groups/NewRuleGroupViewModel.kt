package com.flx_apps.digitaldetox.ui.screens.rule_groups

import android.app.Application
import android.os.Bundle
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.flx_apps.digitaldetox.R
import com.flx_apps.digitaldetox.data.repository.ApplicationInfoRepository
import com.flx_apps.digitaldetox.feature_types.AppExceptionListType
import com.flx_apps.digitaldetox.features.BreakDoomScrollingFeature
import com.flx_apps.digitaldetox.rules.BudgetPeriod
import com.flx_apps.digitaldetox.rules.GroupId
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.RuleGroups
import com.flx_apps.digitaldetox.rules.Step
import com.flx_apps.digitaldetox.util.DistractingAppsHeuristic
import com.flx_apps.digitaldetox.util.RankedAppRow
import com.flx_apps.digitaldetox.util.RankedApps
import com.flx_apps.digitaldetox.util.UsageAccessUtil
import com.flx_apps.digitaldetox.util.appLabel
import com.flx_apps.digitaldetox.util.knownCategoryOf
import com.flx_apps.digitaldetox.websites.Websites
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** The three screens of the setup, in order. */
enum class NewGroupStep { TEMPLATE, WHAT, HOW }

/**
 * Drives the setup of a new group: a template, what counts, how strict. Nothing is written until
 * [create]; leaving the setup leaves the groups as they were. What was entered so far is in the
 * saved state, for when Android ends the process in the background.
 */
@HiltViewModel
class NewRuleGroupViewModel @Inject constructor(
    private val application: Application, savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {
    private companion object {
        const val KEY_SETUP = "setup"
        const val KEY_STEP = "step"
        const val KEY_DRAFT = "draft"
        const val KEY_WEBSITE_CHOICES = "websiteChoices"
        const val KEY_TYPED_WEBSITE = "typedWebsite"
        const val KEY_PENDING_TEMPLATE = "pendingTemplate"
    }

    /**
     * The app or website the setup was opened for, as a group lists it, or null when it starts
     * with the templates. With one, the setup begins on an empty group that names and holds it.
     */
    private val startEntry: String? = savedStateHandle["forEntry"]

    private val _step = MutableStateFlow(
        if (startEntry == null) NewGroupStep.TEMPLATE else NewGroupStep.WHAT
    )
    val step: StateFlow<NewGroupStep> = _step

    /** Every installed app that could be worth a rule, most distracting first. */
    private var installed: List<RankedAppRow>? = null

    /**
     * The apps the list shows: the template's picks first, then the most distracting of the
     * rest; null while the apps are read. Fixed once the template is applied, so unticking a
     * pick does not make it vanish.
     */
    private val _rows = MutableStateFlow<List<RankedAppRow>?>(null)
    val rows: StateFlow<List<RankedAppRow>?> = _rows

    /** Whether the ranking has real usage behind it, so the rows can show it. */
    private val _hasUsageData = MutableStateFlow(false)
    val hasUsageData: StateFlow<Boolean> = _hasUsageData

    private val _draft = MutableStateFlow<GroupDraft?>(null)
    val draft: StateFlow<GroupDraft?> = _draft

    /** The website entries offered as chips: the template's suggestions plus whatever was typed. */
    private val _websiteChoices = MutableStateFlow<List<String>>(emptyList())
    val websiteChoices: StateFlow<List<String>> = _websiteChoices

    /** What is in the field for a website and not a chip yet. */
    private val _typedWebsite = MutableStateFlow("")
    val typedWebsite: StateFlow<String> = _typedWebsite

    /** Whether [typedWebsite] was to be added and names no site. */
    private val _typedWebsiteInvalid = MutableStateFlow(false)
    val typedWebsiteInvalid: StateFlow<Boolean> = _typedWebsiteInvalid

    /** A template chosen before the apps were in, applied once they are. */
    private var pendingTemplate: GroupTemplate? = GroupTemplate.EMPTY.takeIf { startEntry != null }

    init {
        savedStateHandle.get<Bundle>(KEY_SETUP)?.let(::restoreSetup)
        savedStateHandle.setSavedStateProvider(KEY_SETUP, ::saveSetup)
        viewModelScope.launch(Dispatchers.IO) {
            // all of them, not the onboarding's top thirty: a template picks by name
            val (rows, hasUsageData) = RankedApps.load(
                application, UsageAccessUtil.hasUsageAccess(application), limit = Int.MAX_VALUE
            )
            _hasUsageData.value = hasUsageData
            installed = rows
            val template = pendingTemplate
            val restored = _draft.value
            if (template != null) applyTemplate(template, rows)
            else if (restored != null) showRows(restored, rows)
        }
    }

    private fun saveSetup(): Bundle = bundleOf(
        KEY_STEP to _step.value.name,
        KEY_DRAFT to _draft.value,
        KEY_WEBSITE_CHOICES to ArrayList(_websiteChoices.value),
        KEY_TYPED_WEBSITE to _typedWebsite.value,
        KEY_PENDING_TEMPLATE to pendingTemplate?.name,
    )

    private fun restoreSetup(setup: Bundle) {
        setup.classLoader = GroupDraft::class.java.classLoader
        _step.value = setup.getString(KEY_STEP)?.let(NewGroupStep::valueOf) ?: return
        _draft.value = BundleCompat.getParcelable(setup, KEY_DRAFT, GroupDraft::class.java)
        _websiteChoices.value = setup.getStringArrayList(KEY_WEBSITE_CHOICES).orEmpty()
        _typedWebsite.value = setup.getString(KEY_TYPED_WEBSITE).orEmpty()
        pendingTemplate = setup.getString(KEY_PENDING_TEMPLATE)?.let(GroupTemplate::valueOf)
    }

    /** Starts from [template] and moves on to what counts. */
    fun chooseTemplate(template: GroupTemplate) {
        typeWebsite("")
        val rows = installed
        if (rows == null) {
            pendingTemplate = template
            _draft.value = null
        } else {
            applyTemplate(template, rows)
        }
        _step.value = NewGroupStep.WHAT
    }

    private fun applyTemplate(template: GroupTemplate, installed: List<RankedAppRow>) {
        pendingTemplate = null
        val draft = GroupTemplates.draft(application, template, installed).withStartEntry()
        _draft.value = draft
        _websiteChoices.value =
            (GroupTemplates.websiteSuggestions(template) + draft.websites).distinct()
        showRows(draft, installed)
    }

    /** Lists the apps for [draft], its own first. */
    private fun showRows(draft: GroupDraft, installed: List<RankedAppRow>) {
        val (picked, others) = installed.partition { it.packageName in draft.apps }
        val rest = others.take(DistractingAppsHeuristic.MAX_DISPLAYED_APPS)
        _rows.value = picked + rest
        // a pick the ranking left out (the phone's own dialer, a system app without usage) has
        // to be on the list all the same, or it could not be unticked
        val unranked = draft.apps - picked.mapTo(mutableSetOf()) { it.packageName }
        if (unranked.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                val extra = ApplicationInfoRepository.getInstalledApps()
                    .filter { it.packageName in unranked }
                    .map { app ->
                        RankedAppRow(
                            packageName = app.packageName,
                            appName = app.appName,
                            appCategory = app.appCategory,
                            isSystemApp = app.isSystemApp,
                            knownCategory = knownCategoryOf(app.packageName),
                            osCategory = app.osCategory,
                            avgDailyUsageMs = 0L,
                            preChecked = true,
                        )
                    }
                // built anew, not from the rows on show: the same template chosen twice gets here
                // twice, and no app may be on the list more than once
                if (_draft.value?.template == draft.template) _rows.value = picked + extra + rest
            }
        }
    }

    /**
     * Puts the app or website the setup was opened for into the draft, and names an empty group
     * after it. Not where the list holds what the group leaves alone.
     */
    private fun GroupDraft.withStartEntry(): GroupDraft {
        val entry = startEntry ?: return this
        if (listType != AppExceptionListType.ONLY_LIST) return this
        val named = if (template == GroupTemplate.EMPTY) copy(name = application.appLabel(entry)) else this
        return if (Websites.isWebsite(entry)) {
            named.copy(websites = named.websites + entry)
        } else {
            named.copy(apps = named.apps + entry)
        }
    }

    /**
     * Moves on, with a website that was typed but not added yet taken along.
     * @return false when what was typed names no site, which keeps the setup where it is
     */
    fun next(): Boolean {
        if (_step.value == NewGroupStep.WHAT && !addTypedWebsite()) return false
        _step.value = when (_step.value) {
            NewGroupStep.TEMPLATE -> NewGroupStep.WHAT
            else -> NewGroupStep.HOW
        }
        return true
    }

    /** @return false when the setup is on its first screen and there is nothing to go back to */
    fun back(): Boolean {
        _step.value = when (_step.value) {
            NewGroupStep.TEMPLATE -> return false
            // opened for one app, this is where the setup began
            NewGroupStep.WHAT -> if (startEntry != null) return false else NewGroupStep.TEMPLATE
            NewGroupStep.HOW -> NewGroupStep.WHAT
        }
        return true
    }

    private fun edit(change: GroupDraft.() -> GroupDraft) {
        _draft.update { it?.change() }
    }

    fun setName(name: String) = edit { copy(name = name) }

    fun toggleApp(packageName: String) = edit {
        copy(apps = if (packageName in apps) apps - packageName else apps + packageName)
    }

    fun toggleWebsite(entry: String) = edit {
        copy(websites = if (entry in websites) websites - entry else websites + entry)
    }

    fun typeWebsite(text: String) {
        _typedWebsite.value = text
        _typedWebsiteInvalid.value = false
    }

    /** Adds the site in the field as a chip, selected. False when it names no site. */
    fun addTypedWebsite(): Boolean {
        val typed = _typedWebsite.value
        if (typed.isBlank()) return true
        val entry = Websites.siteEntry(typed)
        if (entry == null) {
            _typedWebsiteInvalid.value = true
            return false
        }
        _websiteChoices.update { if (entry in it) it else it + entry }
        edit { copy(websites = websites + entry) }
        typeWebsite("")
        return true
    }

    fun setBudgetMinutes(minutes: Int) = edit { withBudgetMinutes(minutes) }

    private fun GroupDraft.withBudgetMinutes(minutes: Int): GroupDraft {
        val capped = minutes.coerceAtMost(GroupBudgetViewModel.maxMinutes(period))
        val budgetMs = if (capped > 0) TimeUnit.MINUTES.toMillis(capped.toLong()) else RuleGroup.NO_BUDGET
        return copy(
            budgetMs = budgetMs,
            // the gray threshold follows the budget: two thirds in, or from the start without one
            grayAfterMs = if (grayAfterMs == RuleGroup.STEP_OFF) grayAfterMs else defaultGrayAfter(budgetMs)
        )
    }

    /** Switches the period, and cuts a budget down that the new one could never use up. */
    fun setPeriod(period: BudgetPeriod) = edit {
        val switched = copy(period = period)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(budgetMs).toInt()
        if (minutes > GroupBudgetViewModel.maxMinutes(period)) switched.withBudgetMinutes(minutes)
        else switched
    }

    fun setStep(step: Step, on: Boolean) = edit {
        when (step) {
            Step.WAIT -> copy(waitMs = if (on) DefaultWaitMs else 0L)
            Step.GRAY -> copy(grayAfterMs = if (on) defaultGrayAfter(budgetMs) else RuleGroup.STEP_OFF)
            Step.SCROLL_BREAK -> copy(
                scrollBreakAfterMs = if (on) BreakDoomScrollingFeature.DefaultTimeUntilWarningMs else RuleGroup.STEP_OFF
            )

            Step.LOCK -> copy(locks = on)
        }
    }

    fun setSchedule(schedule: SchedulePreset) = edit { copy(schedule = schedule) }

    private fun defaultGrayAfter(budgetMs: Long): Long = RuleGroup.defaultGrayAfterMs(budgetMs)

    /** Writes the draft as a group and returns its id, or null when there is no draft. */
    fun create(): GroupId? {
        val draft = _draft.value ?: return null
        val fallbackName = application.getString(R.string.ruleGroups_unnamed)
        val group = RuleGroups.create {
            name = RuleGroups.uniqueName(draft.name.trim().ifBlank { fallbackName })
            appExceptions = draft.apps + draft.websites
            appExceptionListType = draft.listType
            websiteListType = draft.listType
            scheduleRules = draft.schedule.rules()
            budgetMs = draft.budgetMs
            budgetPeriod = draft.period
            // a lock or a wait left over from a website that was unticked again shows as off
            waitBeforeOpeningMs = if (draft.canHoldBack) draft.waitMs else 0L
            grayAfterMs = draft.grayAfterMs
            scrollBreakAfterMs = draft.scrollBreakAfterMs
            locks = draft.locks && draft.canHoldBack
        }
        RuleGroups.onChanged()
        return group.id
    }
}
