import type { BlurScope, BlurStyle, BlurTarget } from '@/../modules/gender-blur-camera';

export interface SettingsSheetProps {
  visible: boolean;
  onClose: () => void;
  blurTarget: BlurTarget;
  onChangeTarget: (target: BlurTarget) => void;
  blurScope: BlurScope;
  onChangeScope: (scope: BlurScope) => void;
  blurStyle: BlurStyle;
  onChangeStyle: (style: BlurStyle) => void;
  /** 15 (light) to 40 (heavy), in steps of 5. */
  blurRadius: number;
  onChangeRadius: (radius: number) => void;
  /** 0.50 (sensitive) to 0.80 (strict), in steps of 0.05. */
  confidenceThreshold: number;
  onChangeThreshold: (threshold: number) => void;
}

export const TARGET_OPTIONS: { value: BlurTarget; label: string }[] = [
  { value: 'female', label: 'Women' },
  { value: 'male', label: 'Men' },
  { value: 'all', label: 'Everyone' },
];

export const SCOPE_OPTIONS: { value: BlurScope; label: string }[] = [
  { value: 'full_body', label: 'Whole body' },
  { value: 'face_only', label: 'Face only' },
];

export const STYLE_OPTIONS: { value: BlurStyle; label: string }[] = [
  { value: 'gaussian', label: 'Smooth' },
  { value: 'mosaic', label: 'Mosaic' },
];

export const RADIUS = { min: 15, max: 40, step: 5 };
export const THRESHOLD = { min: 0.5, max: 0.8, step: 0.05 };

export function strengthLabel(radius: number) {
  return radius <= 20 ? 'Light' : radius <= 30 ? 'Medium' : 'Heavy';
}

export function sensitivityLabel(threshold: number) {
  return threshold <= 0.55 ? 'Sensitive' : threshold <= 0.7 ? 'Balanced' : 'Strict';
}

/** Rounds a slider value to its step, without float noise. */
export function snap(value: number, step: number) {
  return Math.round(Math.round(value / step) * step * 100) / 100;
}
