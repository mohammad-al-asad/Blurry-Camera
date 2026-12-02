import { useCallback, useEffect, useState } from 'react';
import { AppState, Linking, PermissionsAndroid, Platform } from 'react-native';

export type CameraPermissionState = 'checking' | 'granted' | 'denied' | 'blocked';

const CAMERA = PermissionsAndroid.PERMISSIONS.CAMERA;
const MICROPHONE = PermissionsAndroid.PERMISSIONS.RECORD_AUDIO;

/**
 * Camera access for the capture screen. Asks for the camera (and the microphone, for video
 * sound) on first launch, and re-checks when the user comes back from system Settings.
 */
export function useCameraPermissions() {
  const [state, setState] = useState<CameraPermissionState>(
    Platform.OS === 'android' ? 'checking' : 'granted'
  );

  const request = useCallback(async () => {
    if (Platform.OS !== 'android') return;
    const result = await PermissionsAndroid.requestMultiple([CAMERA, MICROPHONE]);
    const camera = result[CAMERA];
    setState(
      camera === PermissionsAndroid.RESULTS.GRANTED
        ? 'granted'
        : camera === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN
          ? 'blocked'
          : 'denied'
    );
  }, []);

  useEffect(() => {
    if (Platform.OS !== 'android') return;
    let cancelled = false;
    PermissionsAndroid.check(CAMERA).then((granted) => {
      if (cancelled) return;
      if (granted) setState('granted');
      else request();
    });
    // Coming back from Settings may have changed the answer.
    const subscription = AppState.addEventListener('change', (appState) => {
      if (appState !== 'active') return;
      PermissionsAndroid.check(CAMERA).then((granted) => {
        if (granted) setState('granted');
        else setState((previous) => (previous === 'granted' ? 'denied' : previous));
      });
    });
    return () => {
      cancelled = true;
      subscription.remove();
    };
  }, [request]);

  return { state, request, openSettings: () => Linking.openSettings() };
}

/**
 * Asks for the microphone if it was never answered, so videos have sound. Recording still
 * works without it, silently.
 */
export async function ensureMicrophonePermission(): Promise<boolean> {
  if (Platform.OS !== 'android') return true;
  if (await PermissionsAndroid.check(MICROPHONE)) return true;
  const result = await PermissionsAndroid.request(MICROPHONE);
  return result === PermissionsAndroid.RESULTS.GRANTED;
}
