package com.vladimir.messenger.ui.screens.groups

import com.vladimir.messenger.R

/**
 * Вкладки администратора группы/канала. Вынесены из `GroupAdminScreen`
 * (god-файл жёстко на потолке) 2026-12-23: экрану нужны новые параметры
 * вкладки статистики, а файл не имеет права расти.
 */
internal enum class AdminTab(@androidx.annotation.StringRes val titleRes: Int) {
    Overview(R.string.ga_tab_overview),
    Admins(R.string.ga_tab_admins),
    Members(R.string.ga_tab_members),
    Media(R.string.ga_tab_media),
    Files(R.string.ga_tab_files),
    Requests(R.string.ga_tab_requests),
    Invites(R.string.ga_tab_invites),
    Stats(R.string.ga_tab_stats),
    Permissions(R.string.ga_tab_permissions),
}
