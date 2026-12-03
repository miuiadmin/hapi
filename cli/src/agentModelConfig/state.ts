import { chmod, mkdir, readFile, rename, unlink, writeFile } from 'node:fs/promises'
import { dirname } from 'node:path'
import { randomUUID } from 'node:crypto'
import { z } from 'zod'
import { CLAUDE_MANAGED_ENV_KEYS, type ClaudeManagedEnvKey } from '@hapi/protocol/agentModelConfig'

const ClaudeAppliedStateSchema = z.object({
    filePath: z.string().min(1),
    managedEnv: z.record(z.string(), z.string()),
    fileHash: z.string().nullable(),
    /** SHA-256 of ANTHROPIC_AUTH_TOKEN at apply time (never the raw credential). */
    credentialHash: z.string().nullable(),
})

const DshAppliedStateSchema = z.object({
    overlayPath: z.string().min(1),
    baseUrl: z.string().optional(),
    defaultModel: z.string().optional(),
    fileHash: z.string().nullable(),
})

export const AgentModelConfigLocalStateSchema = z.object({
    version: z.literal(1),
    revision: z.number().int().min(1),
    appliedAt: z.number().int().min(0),
    claude: ClaudeAppliedStateSchema.optional(),
    dsh: DshAppliedStateSchema.optional(),
})

export type AgentModelConfigLocalState = {
    version: 1
    revision: number
    appliedAt: number
    claude?: {
        filePath: string
        managedEnv: Partial<Record<ClaudeManagedEnvKey, string>>
        fileHash: string | null
        credentialHash: string | null
    }
    dsh?: {
        overlayPath: string
        baseUrl?: string
        defaultModel?: string
        fileHash: string | null
    }
}

const CLAUDE_KEY_SET: ReadonlySet<string> = new Set(CLAUDE_MANAGED_ENV_KEYS)

function filterManagedEnv(raw: Record<string, string>): Partial<Record<ClaudeManagedEnvKey, string>> {
    const out: Partial<Record<ClaudeManagedEnvKey, string>> = {}
    for (const [key, value] of Object.entries(raw)) {
        if (CLAUDE_KEY_SET.has(key) && typeof value === 'string' && value.length > 0) {
            out[key as ClaudeManagedEnvKey] = value
        }
    }
    return out
}

export class AgentModelConfigStateStore {
    private writeQueue: Promise<void> = Promise.resolve()

    constructor(private readonly stateFile: string) {}

    async read(): Promise<AgentModelConfigLocalState | null> {
        let raw: string
        try {
            raw = await readFile(this.stateFile, 'utf8')
        } catch (error) {
            const code = (error as NodeJS.ErrnoException)?.code
            if (code === 'ENOENT') return null
            return null
        }
        try {
            const parsed = AgentModelConfigLocalStateSchema.safeParse(JSON.parse(raw))
            if (!parsed.success) return null
            return {
                version: 1,
                revision: parsed.data.revision,
                appliedAt: parsed.data.appliedAt,
                ...(parsed.data.claude
                    ? {
                        claude: {
                            filePath: parsed.data.claude.filePath,
                            managedEnv: filterManagedEnv(parsed.data.claude.managedEnv),
                            fileHash: parsed.data.claude.fileHash,
                            credentialHash: parsed.data.claude.credentialHash,
                        },
                    }
                    : {}),
                ...(parsed.data.dsh ? { dsh: parsed.data.dsh } : {}),
            }
        } catch {
            return null
        }
    }

    async write(state: AgentModelConfigLocalState): Promise<void> {
        const run = this.writeQueue.then(() => this.writeAtomic(state), () => this.writeAtomic(state))
        this.writeQueue = run.then(() => undefined, () => undefined)
        return await run
    }

    private async writeAtomic(state: AgentModelConfigLocalState): Promise<void> {
        const dir = dirname(this.stateFile)
        await mkdir(dir, { recursive: true, mode: 0o700 })
        const tmpPath = `${this.stateFile}.tmp-${randomUUID()}`
        const content = JSON.stringify(state, null, 2) + '\n'
        try {
            await writeFile(tmpPath, content, { encoding: 'utf8', mode: 0o600 })
            await chmod(tmpPath, 0o600)
            await rename(tmpPath, this.stateFile)
        } catch (error) {
            await unlink(tmpPath).catch(() => undefined)
            throw error
        }
    }
}
