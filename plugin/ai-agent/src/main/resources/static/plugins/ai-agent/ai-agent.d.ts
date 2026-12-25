/** Browser side effects for Special:AiAgent. NDJSON over POST /api/ai-agent/stream.
 * Stop a turn by requestId. Batch confirmation requires the ordered proposal IDs in reviewed.
 */
export interface AgentTurn {
    requestId: string;
    session: string;
    provider: string;
    model?: string;
    effort?: string;
    message: string;
    tool: string;
    term: string;
    attachmentNames?: string[];
    visionProvider?: string;
    visionModel?: string;
    files?: Array<{name: string; data: string}>;
    images: Array<{mediaType: 'image/png' | 'image/jpeg'; data: string}>;
}
export interface AgentActivity {
    turn: string; index: number; kind: string; detail: string;
    state: 'running' | 'done' | 'missing' | 'failed' | 'legacy';
    ms?: number; count?: number; size?: number; bytes?: number;
    replaced?: boolean; revisionId?: number;
}
export type AgentEvent = {activity: AgentActivity} | {step: string} | {delta: string} |
    {result: {code: number; message: string; data: Record<string, unknown> | null}};
