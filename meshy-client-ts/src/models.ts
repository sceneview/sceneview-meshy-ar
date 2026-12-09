/** Meshy model docs: fixed Smart Topology geometry for a mobile face-count budget. */
export const MOBILE_GEOMETRY_MODEL = "meshy-t2.5";

/** Mobile defaults: override request fields when generating a different kind of asset. */
export const MOBILE_POLYCOUNT = 30_000;
export const MOBILE_TEXTURE_RESOLUTION = "2k";
/** Meshy model docs: Meshy 7 supports a text prompt and PBR with every geometry model. */
export const MOBILE_TEXTURE_MODEL = "meshy-7";
export const MOBILE_AUTO_SIZE = true;
export const MOBILE_ORIGIN_AT = "bottom";
export const MOBILE_ENABLE_PBR = true;
export const TASK_TIMEOUT_MILLIS = 10 * 60 * 1000;

/**
 * An untextured mesh request, using the same wire names as Meshy v2. Meshy model docs:
 * Smart Topology targets up to 30,000 triangles directly and ignores should_remesh.
 * The sample proxy keeps only the prompt and sends these TypeScript defaults to Meshy.
 * Kotlin defaults apply when a server calls Meshy directly with the Kotlin client.
 */
export interface TextPreviewRequest {
  prompt: string;
  should_texture?: boolean;
  ai_model?: string;
  auto_size?: boolean;
  origin_at?: string;
  target_formats?: string[];
  target_polycount?: number;
}

/**
 * PBR textures for a successful preview. Meshy Retexture docs: with input_task_id and kept UVs,
 * the mesh keeps its size and position. Otherwise it keeps its size and Meshy centers it.
 * A preview older than three days fails Retexture with input_task_expired (except Enterprise).
 */
export interface RefineRequest {
  input_task_id: string;
  texture_prompt: string;
  texture_model?: string;
  uv_mode?: string;
  enable_pbr?: boolean;
  texture_resolution?: string;
  target_formats?: string[];
}

export const TEXT_PREVIEW_DEFAULTS = {
  should_texture: false,
  ai_model: MOBILE_GEOMETRY_MODEL,
  auto_size: MOBILE_AUTO_SIZE,
  origin_at: MOBILE_ORIGIN_AT,
  target_formats: ["glb"],
  target_polycount: MOBILE_POLYCOUNT,
} satisfies Omit<TextPreviewRequest, "prompt">;

export const REFINE_DEFAULTS = {
  texture_model: MOBILE_TEXTURE_MODEL,
  // Meshy Retexture docs: "auto" keeps usable UVs and generates new ones otherwise.
  // "preserve" fails with model_insufficient_uv when all UVs fit in a box smaller than
  // 5% of the UV square. A model without UVs gets new ones in every mode.
  uv_mode: "auto",
  enable_pbr: MOBILE_ENABLE_PBR,
  texture_resolution: MOBILE_TEXTURE_RESOLUTION,
  target_formats: ["glb"],
} satisfies Omit<RefineRequest, "input_task_id" | "texture_prompt">;

export type TaskStatus = "PENDING" | "IN_PROGRESS" | "SUCCEEDED" | "FAILED" | "CANCELED";
export interface TaskError {
  type: string;
  code?: string | null;
  message: string;
  doc_url?: string | null;
}
export interface TaskOutput {
  model_urls?: { glb?: string | null } | null;
  thumbnail_url?: string | null;
  rigged_character_glb_url?: string | null;
  basic_animations?: { walking_glb_url?: string | null; running_glb_url?: string | null } | null;
  animation_glb_url?: string | null;
  motion_url?: string | null;
  riggable?: boolean;
  animatable?: boolean;
  animation_type?: string;
  reasons?: { code: string; message: string }[];
}

/** Unified v2 task; future status strings remain pollable until the overall deadline. */
export interface MeshyTask {
  id: string;
  type?: string;
  status: TaskStatus | (string & {});
  progress?: number;
  input?: Record<string, unknown> | null;
  output?: TaskOutput | null;
  task_error?: TaskError | null;
  created_at?: number;
  started_at?: number | null;
  finished_at?: number | null;
}

export interface ApiError {
  type?: string | null;
  code?: string | null;
  message?: string;
  doc_url?: string | null;
}

/** Rigging docs: "The character must face the +Z axis"; maximum 380,000 triangles.
 * https://docs.meshy.ai/api/v2/rigging.md
 */
export type RiggingRequest = ({ input_task_id: string; model_url?: never } |
  { model_url: string; input_task_id?: never }) & {
  animation_type?: "biped" | "quadruped";
  height_meters?: number;
};
/** https://docs.meshy.ai/api/v2/rigging-check.md: output has no file URLs. */
export interface RiggingCheckRequest { input_task_id: string }
/** Animation docs: "Send exactly one of action_id, action_ids, and motion_task_id".
 * https://docs.meshy.ai/api/v2/animation.md
 */
export type AnimationRequest = { rig_task_id: string } & (
  { action_id: number; action_ids?: never; motion_task_id?: never } |
  { action_ids: number[]; action_id?: never; motion_task_id?: never } |
  { motion_task_id: string; action_id?: never; action_ids?: never }
);
/** Text to Motion docs: "from 2 to 10 in steps of 0.5" seconds, at most 400 characters.
 * https://docs.meshy.ai/api/v2/text-to-motion.md
 */
export interface TextToMotionRequest { prompt: string; duration: number; mode?: "swift" | "prime" }
/** Free array response; key is the GLB clip name. */
export interface LibraryAnimation {
  action_id: number; name: string; key: string; category: string; sub_category: string;
  preview_url: string; rig_type: "biped" | "quadruped";
}
