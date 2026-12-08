import { readFileSync, realpathSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { resolveDshAcpCommand } from './dshBackend'

/** Shared by machine capability advertisement and each actual invocation. */
export function resolveDshHistoricalToolchain(): { node: string; bin: string } | null {
    if (typeof Bun === 'undefined' || process.platform === 'win32') return null
    try {
        const { command, args } = resolveDshAcpCommand()
        const profile = args[0] === '--profile' ? args[1] : undefined
        if (profile !== 'acp') return null
        const node = Bun.which('node')
        const dsh = Bun.which(command)
        if (!node || !dsh) return null
        const bin = realpathSync(dsh)
        const manifest = JSON.parse(readFileSync(join(dirname(bin), '..', 'package.json'), 'utf8')) as { name?: string; version?: string }
        // The controller and strict durable-event proof use the tested RC5
        // contract. Do not assume untested ACP adapters expose those APIs.
        return manifest?.name === '@deepseek-ai/dsh' && manifest.version === '0.2.2-rc.5' ? { node, bin } : null
    } catch {
        return null
    }
}
