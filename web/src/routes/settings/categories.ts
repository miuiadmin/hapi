export const settingsCategories = [
    { id: 'general', path: '/settings/general', titleKey: 'settings.general.title' },
    { id: 'display', path: '/settings/display', titleKey: 'settings.display.title' },
    { id: 'chat', path: '/settings/chat', titleKey: 'settings.chat.title' },
    { id: 'shortcuts', path: '/settings/shortcuts', titleKey: 'settings.shortcuts.title' },
    { id: 'voice', path: '/settings/voice', titleKey: 'settings.voice.title' },
    { id: 'machines', path: '/settings/machines', titleKey: 'settings.machines.title' },
    { id: 'models', path: '/settings/models', titleKey: 'settings.models.title' },
    // Listed under the model settings it belongs to, in the nav as on the page.
    { id: 'modelsAdvanced', path: '/settings/models/advanced', titleKey: 'settings.models.advanced.title', nested: true },
    { id: 'storage', path: '/settings/storage', titleKey: 'settings.storage.title' },
    { id: 'usage', path: '/settings/usage', titleKey: 'settings.usage.title' },
    { id: 'about', path: '/settings/about', titleKey: 'settings.about.title' },
] as const

export type SettingsCategory = typeof settingsCategories[number]

export function getSettingsCategory(pathname: string): SettingsCategory | undefined {
    // The longest path wins: `/settings/models/advanced` is the advanced page, not its parent.
    let match: SettingsCategory | undefined
    for (const category of settingsCategories) {
        const under = pathname === category.path || pathname.startsWith(`${category.path}/`)
        if (under && (!match || category.path.length > match.path.length)) {
            match = category
        }
    }
    return match
}
