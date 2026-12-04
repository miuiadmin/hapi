import { describe, expect, it } from 'vitest'
import { getSettingsCategory, settingsCategories } from './categories'

describe('settings categories', () => {
    it('tells the advanced model settings page from the page it sits under', () => {
        expect(getSettingsCategory('/settings/models')?.id).toBe('models')
        expect(getSettingsCategory('/settings/models/advanced')?.id).toBe('modelsAdvanced')
        expect(getSettingsCategory('/settings/models/anything-else')?.id).toBe('models')
        expect(getSettingsCategory('/sessions')).toBeUndefined()
    })

    it('lists the advanced page right after the model settings, and keeps the other order', () => {
        const ids = settingsCategories.map((category) => category.id)
        expect(ids.indexOf('modelsAdvanced')).toBe(ids.indexOf('models') + 1)
        expect(ids).toEqual([
            'general', 'display', 'chat', 'shortcuts', 'voice', 'machines', 'models', 'modelsAdvanced', 'storage', 'usage', 'about',
        ])
    })
})
