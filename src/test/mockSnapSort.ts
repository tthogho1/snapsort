/**
 * Jest double of the SnapSort TurboModule. Progress events go through DeviceEventEmitter,
 * which is what NativeEventEmitter listens to.
 */
import { DeviceEventEmitter } from 'react-native';
import type { BatchStatus, Settings } from '../types';

export const EMPTY_SETTINGS: Settings = {
  targetFolderUri: null,
  targetFolderName: null,
  awsRegion: null,
  bucket: null,
  basePrefix: null,
  identityPoolId: null,
  confidenceThreshold: 0.5,
};

export const COMPLETE_SETTINGS: Settings = {
  targetFolderUri: 'content://tree/photos',
  targetFolderName: 'photos',
  awsRegion: 'ap-northeast-1',
  bucket: 'snapsort-photos',
  basePrefix: 'snapsort',
  identityPoolId: 'ap-northeast-1:12345678-90ab-cdef-1234-567890abcdef',
  confidenceThreshold: 0.5,
};

export function status(partial: Partial<BatchStatus> = {}): BatchStatus {
  return {
    runId: 'run-1',
    state: 'RUNNING',
    total: 10,
    processed: 0,
    uploaded: 0,
    failed: 0,
    unknown: 0,
    startedAt: '2026-12-06T10:15:30.000+09:00',
    finishedAt: null,
    errorCode: null,
    ...partial,
  };
}

export function emitProgress(s: BatchStatus) {
  DeviceEventEmitter.emit('onBatchProgress', s);
}

/** A Promise that the test settles from outside (to order events deterministically). */
export function deferred<T = void>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

/** Clears call history and restores the default implementations of a createNativeMock() double. */
export function resetNativeMock(native: ReturnType<typeof createNativeMock>) {
  const defaults = createNativeMock();
  for (const key of Object.keys(defaults) as (keyof typeof defaults)[]) {
    const fn = native[key] as jest.Mock;
    fn.mockReset();
    fn.mockImplementation((defaults[key] as jest.Mock).getMockImplementation());
  }
}

/** A few COCO labels, in class-id order, standing in for the model's label list. */
export const MODEL_LABELS = ['person', 'bicycle', 'car', 'dog', 'cat'];

export function createNativeMock() {
  return {
    getSettings: jest.fn(async () => EMPTY_SETTINGS),
    saveSettings: jest.fn(async () => ({ ok: true, errors: [] as { field: string; code: string }[] })),
    pickTargetFolder: jest.fn(async (): Promise<{ uri: string; name: string } | null> => null),
    testConnection: jest.fn(async () => ({ ok: true, errorCode: null as string | null })),
    getModelInfo: jest.fn(async () => ({ name: 'yolo26n-coco', version: '1', numClasses: 80, inputSize: 640 })),
    getModelLabels: jest.fn(async () => MODEL_LABELS),
    getAutoCaptureSettings: jest.fn(async () => ({ enabled: false, labels: [] as string[] })),
    saveAutoCaptureSettings: jest.fn(async (input: { enabled: boolean; labels: string[] }) => ({
      enabled: input.enabled,
      labels: input.labels.filter(l => MODEL_LABELS.includes(l)),
    })),
    // Tests run in Japanese unless they choose otherwise (the existing tests check Japanese text).
    getLanguageSettings: jest.fn(async () => ({ language: 'auto', deviceLanguage: 'ja' })),
    saveLanguage: jest.fn(async (_language: string) => undefined),
    startBatch: jest.fn(async () => 'run-1'),
    cancelBatch: jest.fn(async () => undefined),
    getBatchStatus: jest.fn(async (): Promise<BatchStatus | null> => null),
    addListener: jest.fn(),
    removeListeners: jest.fn(),
  };
}
