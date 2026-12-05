/**
 * Codegen spec of the SnapSort TurboModule (source of truth for the JS <-> Kotlin contract).
 * docs/specs/detailed-design.md 6-1. Only getModelInfo is implemented so far; the remaining
 * functions are added by later features.
 */
import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export type ModelInfo = {
  name: string;
  version: string;
  numClasses: number;
  inputSize: number;
};

export interface Spec extends TurboModule {
  getModelInfo(): Promise<ModelInfo>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('SnapSort');
