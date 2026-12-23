/**
 * Codegen spec of the SnapSort TurboModule: the source of truth for the JS <-> Kotlin contract
 * (docs/specs/detailed-design.md 6-1). Camera functions live in SnapCameraViewNativeComponent
 * (camera-capture feature).
 *
 * Codegen does not accept utility types (Omit etc.), so every type is written out.
 */
import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export type Settings = {
  targetFolderUri: string | null;
  targetFolderName: string | null;
  awsRegion: string | null;
  bucket: string | null;
  basePrefix: string | null;
  identityPoolId: string | null;
  confidenceThreshold: number;
};

/** What the settings screen saves. The folder is saved by pickTargetFolder, not here. */
export type SettingsInput = {
  awsRegion: string | null;
  bucket: string | null;
  basePrefix: string | null;
  identityPoolId: string | null;
  confidenceThreshold: number;
};

/** `field` is a SettingsInput key, or `targetFolderUri`; `code` is a V_* code (5-1-2). */
export type FieldError = { field: string; code: string };
export type SaveResult = { ok: boolean; errors: FieldError[] };
export type FolderInfo = { uri: string; name: string };
export type ConnectionResult = { ok: boolean; errorCode: string | null };
export type ModelInfo = {
  name: string;
  version: string;
  numClasses: number;
  inputSize: number;
};

/** Auto-capture choices from the camera screen (O-05). */
export type AutoCaptureSettings = {
  enabled: boolean;
  labels: string[];
};

/**
 * UI language (O-06). `language` is the saved setting: 'auto' | 'ja' | 'en'. `deviceLanguage` is
 * what 'auto' resolves to ('ja' | 'en'): the app's Android locale, including Android 13+ per-app languages.
 */
export type LanguageSettings = {
  language: string;
  deviceLanguage: string;
};

/** `state` is a RunState; times are ISO 8601 with the device offset. processed = uploaded + failed. */
export type BatchStatus = {
  runId: string;
  state: string;
  total: number;
  processed: number;
  uploaded: number;
  failed: number;
  unknown: number;
  startedAt: string;
  finishedAt: string | null;
  errorCode: string | null;
};

export interface Spec extends TurboModule {
  getSettings(): Promise<Settings>;
  /** Rejects with E_BATCH_RUNNING while a batch is active. */
  saveSettings(input: SettingsInput): Promise<SaveResult>;
  /** Opens the system folder picker; null when cancelled. Rejects E_PICK_FAILED / E_NO_ACTIVITY. */
  pickTargetFolder(): Promise<FolderInfo | null>;
  /** Checks that Cognito gives credentials for the saved settings. */
  testConnection(): Promise<ConnectionResult>;
  getModelInfo(): Promise<ModelInfo>;
  /** The bundled model's labels in class-id order (auto-capture targets). Rejects MODEL_INVALID. */
  getModelLabels(): Promise<string[]>;
  /** Saved choices; labels the current model does not have are left out. */
  getAutoCaptureSettings(): Promise<AutoCaptureSettings>;
  /** Saves the choices, dropping labels the model does not have; resolves with what was saved. */
  saveAutoCaptureSettings(input: AutoCaptureSettings): Promise<AutoCaptureSettings>;
  getLanguageSettings(): Promise<LanguageSettings>;
  saveLanguage(language: string): Promise<void>;
  /** Starts the batch, or returns the active run's ID. */
  startBatch(): Promise<string>;
  cancelBatch(): Promise<void>;
  /** The active run, or the latest one; null before the first run. */
  getBatchStatus(): Promise<BatchStatus | null>;
  /** Event 'onBatchProgress' (payload BatchStatus). Required by NativeEventEmitter. */
  addListener(eventName: string): void;
  removeListeners(count: number): void;
}

export default TurboModuleRegistry.getEnforcing<Spec>('SnapSort');
