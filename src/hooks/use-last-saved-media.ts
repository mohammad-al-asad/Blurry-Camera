import { useSyncExternalStore } from 'react';

/** The photo or video most recently saved to the gallery, shown as the camera's thumbnail. */
export interface SavedMedia {
  /** The gallery (MediaStore) uri. */
  uri: string;
  kind: 'photo' | 'video';
}

let current: SavedMedia | null = null;
const listeners = new Set<() => void>();

export function setLastSavedMedia(media: SavedMedia) {
  current = media;
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function useLastSavedMedia(): SavedMedia | null {
  return useSyncExternalStore(subscribe, () => current);
}
