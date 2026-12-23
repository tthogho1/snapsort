/**
 * Thin wrapper over the SnapSort TurboModule (detailed-design 2-1): the module's functions
 * plus a typed subscription to batch progress events.
 */
import { NativeEventEmitter } from 'react-native';
import NativeSnapSort from '../specs/NativeSnapSort';
import type { BatchStatus } from '../types';

const EVENT_BATCH_PROGRESS = 'onBatchProgress';

let emitter: NativeEventEmitter | null = null;
const getEmitter = () => (emitter ??= new NativeEventEmitter(NativeSnapSort));

export type Unsubscribe = () => void;

export const snapSort = {
  getSettings: () => NativeSnapSort.getSettings(),
  saveSettings: (input: Parameters<typeof NativeSnapSort.saveSettings>[0]) =>
    NativeSnapSort.saveSettings(input),
  pickTargetFolder: () => NativeSnapSort.pickTargetFolder(),
  testConnection: () => NativeSnapSort.testConnection(),
  getModelInfo: () => NativeSnapSort.getModelInfo(),
  getModelLabels: () => NativeSnapSort.getModelLabels(),
  getAutoCaptureSettings: () => NativeSnapSort.getAutoCaptureSettings(),
  saveAutoCaptureSettings: (input: Parameters<typeof NativeSnapSort.saveAutoCaptureSettings>[0]) =>
    NativeSnapSort.saveAutoCaptureSettings(input),
  getLanguageSettings: () => NativeSnapSort.getLanguageSettings(),
  saveLanguage: (language: string) => NativeSnapSort.saveLanguage(language),
  startBatch: () => NativeSnapSort.startBatch(),
  cancelBatch: () => NativeSnapSort.cancelBatch(),
  getBatchStatus: () => NativeSnapSort.getBatchStatus(),

  /** Called after every photo and on every state change of a run. */
  onBatchProgress(cb: (status: BatchStatus) => void): Unsubscribe {
    const sub = getEmitter().addListener(EVENT_BATCH_PROGRESS, (...args: readonly Object[]) =>
      cb(args[0] as BatchStatus),
    );
    return () => sub.remove();
  },
};
