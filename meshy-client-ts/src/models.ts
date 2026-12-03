/** Mobile defaults: override request fields when generating a different kind of asset. */
export const MOBILE_POLYCOUNT = 30_000;
export const MOBILE_TEXTURE_RESOLUTION = "2k";
export const MOBILE_TEXTURE_MODEL = "meshy-7";
export const MOBILE_AUTO_SIZE = true;
export const MOBILE_ORIGIN_AT = "bottom";
export const MOBILE_ENABLE_PBR = true;
export const TASK_TIMEOUT_MILLIS = 10 * 60 * 1000;

/** An untextured mesh request, using the same wire names as Meshy v2. */
export interface TextPreviewRequest {
  prompt: string;
  should_texture?: boolean;
  ai_model?: string;
  auto_size?: boolean;
  origin_at?: string;
  target_formats?: string[];
  should_remesh?: boolean;
  target_polycount?: number;
}

/**
 * PBR textures for a successful preview. Meshy Retexture docs: with input_task_id and kept UVs,
 * the mesh keeps its size and position. Otherwise it keeps its size and Meshy centers it.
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
  ai_model: "latest",
  auto_size: MOBILE_AUTO_SIZE,
  origin_at: MOBILE_ORIGIN_AT,
  target_formats: ["glb"],
  should_remesh: true,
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
