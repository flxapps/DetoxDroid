package com.flx_apps.digitaldetox.rules

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flx_apps.digitaldetox.data.DataStore
import com.flx_apps.digitaldetox.data.DataStoreProperty
import com.flx_apps.digitaldetox.data.removeKeysWithPrefix
import com.flx_apps.digitaldetox.features.CommitmentPasswordFeature
import com.flx_apps.digitaldetox.util.RulesClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.SecureRandom
import java.time.LocalDateTime

/**
 * The groups the user has, in the order they are shown. Each group keeps its own fields under its
 * id (see [RuleGroup]); this object only keeps the ids, so the settings file carries the groups
 * without knowing about them.
 *
 * Reads come from a snapshot, so the service can ask for the groups on every app switch while a
 * screen is editing one. Every change ends in [onChanged], which is what makes it take effect.
 */
object RuleGroups {
    private const val ID_PREFIX = "group_"
    private const val ORDER_SEPARATOR = ","

    /** The number [uniqueName] puts behind a name. */
    private val TRAILING_NUMBER = Regex(" \\d+$")

    /**
     * Stands for every group at once: what the onboarding and the brake ask about when they mean
     * all of them, and what the commitment password's lock list held before groups could be
     * locked one by one.
     */
    const val LOCK_ID = "RuleGroups"

    /** The ids in display order. */
    private var order: String by DataStoreProperty(stringPreferencesKey("ruleGroups_order"), "")

    /**
     * Which shape the stored groups have. 0 means no groups were ever written, which is what the
     * migration from the feature lists looks for.
     * @see RuleGroupsMigration
     */
    var storeVersion: Int by DataStoreProperty(intPreferencesKey("ruleGroups_version"), 0)

    @Volatile
    private var groups: List<RuleGroup> = order.split(ORDER_SEPARATOR)
        .filter { it.isNotBlank() }
        .map { RuleGroup(it) }

    private val _changes = MutableStateFlow(0L)

    /** Bumped by [onChanged], for the screens that show the groups. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    /** Every group, in display order. */
    val all: List<RuleGroup> get() = groups

    fun get(id: GroupId): RuleGroup? = groups.firstOrNull { it.id == id }

    /** Whether [id] names a group rather than a feature, by the prefix every group id carries. */
    fun isGroupId(id: String): Boolean = id.startsWith(ID_PREFIX)

    /** The groups that are switched on. */
    fun enabled(): List<RuleGroup> = groups.filter { it.isEnabled }

    /** The groups that count right now, see [RuleGroup.isActiveAt]. */
    fun active(atDateTime: LocalDateTime = RulesClock.now()): List<RuleGroup> =
        groups.filter { it.isActiveAt(atDateTime) }

    /**
     * Adds a group and hands it to [configure] before anything can see it. The caller calls
     * [onChanged] once it is done with it.
     */
    @Synchronized
    fun create(configure: RuleGroup.() -> Unit = {}): RuleGroup {
        val group = RuleGroup(newId()).apply(configure)
        group.normalize()
        groups = groups + group
        order = groups.joinToString(ORDER_SEPARATOR) { it.id }
        return group
    }

    /** Removes the group, every key it stored, and what else still names it. */
    @Synchronized
    fun delete(id: GroupId) {
        if (groups.none { it.id == id }) return
        groups = groups.filterNot { it.id == id }
        order = groups.joinToString(ORDER_SEPARATOR) { it.id }
        GroupBudgets.forget(id)
        CommitmentPasswordFeature.forgetLockable(id)
        DataStore.removeKeysWithPrefix("${id}_")
        onChanged()
    }

    /**
     * [name], or [name] with a number behind it where a group of that name exists already.
     */
    fun uniqueName(name: String): String {
        val taken = groups.mapTo(mutableSetOf()) { it.name }
        if (name !in taken) return name
        var n = 2
        while ("$name $n" in taken) n++
        return "$name $n"
    }

    /**
     * Adds a copy of the group with [id]: the same rule under the next free name after [name],
     * counting its own time from nothing. The caller calls [onChanged].
     * @return the copy, or null when there is no such group
     */
    @Synchronized
    fun duplicate(id: GroupId, name: String): RuleGroup? {
        val source = get(id) ?: return null
        // a copy of "Feeds 2" is "Feeds 3" where there is a "Feeds", rather than "Feeds 2 2"
        val base = name.replace(TRAILING_NUMBER, "")
        val copyName = uniqueName(if (groups.any { it.name == base }) base else name)
        return create {
            source.copyRuleTo(this)
            this.name = copyName
        }
    }

    /**
     * Makes a change to any group take effect: the screens redraw, the step features start or
     * stop, and the app in front is judged again.
     */
    fun onChanged() {
        groups.forEach { it.normalize() }
        _changes.update { it + 1 }
        Rules.onGroupsChanged()
    }

    private fun newId(): GroupId {
        val random = SecureRandom()
        while (true) {
            val id = ID_PREFIX + List(8) { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
            if (groups.none { it.id == id }) return id
        }
    }
}
