/**
 * Shared types (detailed-design 2-1). The shapes come from the Codegen spec, which is the
 * source of truth; this file only adds the narrower unions JS code relies on.
 */
export type {
  BatchStatus,
  ConnectionResult,
  FieldError,
  FolderInfo,
  ModelInfo,
  SaveResult,
  Settings,
  SettingsInput,
} from './specs/NativeSnapSort';

/** BatchStatus.state values (detailed-design 5-2-1). */
export type RunState = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';

/** SettingsInput keys plus the folder, as used in FieldError.field. */
export type SettingsField =
  | 'targetFolderUri'
  | 'awsRegion'
  | 'bucket'
  | 'basePrefix'
  | 'identityPoolId'
  | 'confidenceThreshold';
