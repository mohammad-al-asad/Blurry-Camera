import React, { useState, useRef, useEffect, useCallback } from 'react';
import {
  View,
  Text,
  StyleSheet,
  Pressable,
  Alert,
  Image,
  LayoutChangeEvent,
  GestureResponderEvent,
} from 'react-native';
import { useRouter, useLocalSearchParams } from 'expo-router';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Ionicons } from '@expo/vector-icons';
import { useVideoPlayer, VideoView } from 'expo-video';
import Animated, {
  FadeIn,
  FadeInDown,
  FadeOut,
  FadeOutUp,
  useAnimatedStyle,
  useSharedValue,
  withTiming,
} from 'react-native-reanimated';
import CircularActionDial, { type EditorTool } from '@/components/CircularActionDial';
import {
  GenderBlurCameraModule,
  BlurScope,
  BlurStyle,
  BlurOverride,
  RenderedMedia,
} from '@/../modules/gender-blur-camera';
import { setLastSavedMedia } from '@/hooks/use-last-saved-media';

type ReviewParams = {
  kind?: 'photo' | 'video';
  /** The clean (unblurred) capture. Private; only blurred renders are ever shown or saved. */
  mediaUri?: string;
  metaUri?: string;
  /** Photos arrive with a first blurred render already made. */
  renderedUri?: string;
  width?: string;
  height?: string;
  blurStyle?: BlurStyle;
  blurScope?: BlurScope;
  blurRadius?: string;
};

/** How the blur looks: the dial's Type, Strength and Cover. */
type Look = { style: BlurStyle; radius: number; scope: BlurScope };

/** The renderer's strength for a blur radius: 1 at the default radius, 25. */
const strengthOf = (radius: number) => Math.min(Math.max(radius / 25, 0.4), 2.5);

/** Radius of a manual blur spot, as a fraction of the media width. */
const SPOT_RADIUS = 0.1;
const ACCENT = '#38BDF8';

const TOOL_HINTS: Record<Exclude<EditorTool, 'none'>, { icon: React.ComponentProps<typeof Ionicons>['name']; text: string }> = {
  background: { icon: 'aperture-outline', text: 'Tap a person to keep them sharp and blur the background' },
  blur: { icon: 'add-circle-outline', text: 'Tap a person or spot to blur it' },
  unblur: { icon: 'eye-outline', text: 'Tap a blurred person or spot to unblur it' },
};

export default function ReviewScreen() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const params = useLocalSearchParams<ReviewParams>();

  const isVideo = params.kind !== 'photo';
  const mediaUri = params.mediaUri;
  const metaUri = params.metaUri;
  const initialRender: RenderedMedia | null =
    !isVideo && params.renderedUri
      ? {
          uri: params.renderedUri,
          width: Number(params.width) || 0,
          height: Number(params.height) || 0,
        }
      : null;

  const [activeTool, setActiveTool] = useState<EditorTool>('none');
  // Starts as the camera's settings, which made the first render.
  const [look, setLook] = useState<Look>(() => ({
    style: params.blurStyle === 'mosaic' ? 'mosaic' : 'gaussian',
    radius: Math.min(Math.max(Number(params.blurRadius) || 25, 15), 40),
    scope: params.blurScope === 'face_only' ? 'face_only' : 'full_body',
  }));
  const [overrides, setOverrides] = useState<BlurOverride[]>([]);
  const [isSaving, setIsSaving] = useState(false);
  const [isRendering, setIsRendering] = useState(isVideo);
  const [isLookingUp, setIsLookingUp] = useState(false);
  const [renderError, setRenderError] = useState<string | null>(null);
  const [rendered, setRendered] = useState<RenderedMedia | null>(initialRender);
  const [viewSize, setViewSize] = useState({ width: 0, height: 0 });
  const [percent, setPercent] = useState(0);
  // False from a video source swap until its first frame is on screen, so no black flash shows.
  const [frameReady, setFrameReady] = useState(true);
  const frameTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const progress = useSharedValue(0);

  // Back to the camera, even when the editor is the only screen (opened from a link).
  const leave = () => {
    if (router.canGoBack()) router.back();
    else router.replace('/');
  };

  // Every render made here; all are private cache files, deleted when the screen closes.
  const renderedUriRef = useRef<string | null>(initialRender?.uri ?? null);
  const renderIdRef = useRef(0);

  const player = useVideoPlayer(null, (p) => {
    p.loop = true;
  });

  // Progress of the current render, from the native renderer.
  useEffect(() => {
    const subscription = GenderBlurCameraModule.addListener('onRenderProgress', (event) => {
      if (event.renderId !== renderIdRef.current) return;
      progress.set(withTiming(event.progress, { duration: 180 }));
      setPercent(Math.round(event.progress * 100));
    });
    return () => subscription.remove();
  }, [progress]);

  // Renders the clean capture with the current edits, then swaps it in.
  const renderMedia = useCallback(
    async (nextOverrides: BlurOverride[], nextLook: Look) => {
      if (!mediaUri || !metaUri) return;
      const renderId = ++renderIdRef.current;
      progress.set(0);
      setPercent(0);
      setIsRendering(true);
      setRenderError(null);
      try {
        const options = {
          metaUri,
          overrides: nextOverrides,
          blurStyle: nextLook.style,
          blurScope: nextLook.scope,
          blurStrength: strengthOf(nextLook.radius),
          renderId,
        };
        const result = isVideo
          ? await GenderBlurCameraModule.renderBlurredVideoAsync({ ...options, videoUri: mediaUri })
          : await GenderBlurCameraModule.renderBlurredPhotoAsync({ ...options, photoUri: mediaUri });
        if (renderId !== renderIdRef.current) {
          // A newer edit started meanwhile; this render is already stale.
          GenderBlurCameraModule.deleteFilesAsync([result.uri]).catch(() => {});
          return;
        }
        const previous = renderedUriRef.current;
        renderedUriRef.current = result.uri;
        if (isVideo) {
          setFrameReady(false);
          if (frameTimerRef.current) clearTimeout(frameTimerRef.current);
          // In case the first-frame event never arrives.
          frameTimerRef.current = setTimeout(() => setFrameReady(true), 2500);
          await player.replaceAsync({ uri: result.uri });
          player.play();
        }
        setRendered(result);
        if (previous && previous !== result.uri) {
          GenderBlurCameraModule.deleteFilesAsync([previous]).catch(() => {});
        }
      } catch (e: any) {
        if (renderId === renderIdRef.current) {
          setRenderError(e?.message ?? 'Could not apply the blur.');
        }
      } finally {
        if (renderId === renderIdRef.current) setIsRendering(false);
      }
    },
    [mediaUri, metaUri, isVideo, player, progress]
  );

  // Videos are recorded clean; make the first blurred render now.
  const initialLookRef = useRef(look);
  useEffect(() => {
    if (isVideo && mediaUri) renderMedia([], initialLookRef.current);
  }, [isVideo, mediaUri, renderMedia]);

  // Closing the editor deletes the clean capture and every render. Saved media lives on as a
  // separate copy in the gallery.
  useEffect(() => {
    return () => {
      renderIdRef.current++;
      if (frameTimerRef.current) clearTimeout(frameTimerRef.current);
      const files = [mediaUri, metaUri, renderedUriRef.current].filter(Boolean) as string[];
      GenderBlurCameraModule.deleteFilesAsync(files).catch(() => {});
    };
  }, [mediaUri, metaUri]);

  const handleLayout = (e: LayoutChangeEvent) => {
    const { width, height } = e.nativeEvent.layout;
    setViewSize({ width, height });
  };

  /** A tap in the viewer -> 0..1 across the media, which is letterboxed ("contain"). */
  const toMediaPoint = (locationX: number, locationY: number) => {
    if (!rendered || viewSize.width === 0 || viewSize.height === 0) return null;
    const mediaAspect =
      rendered.width > 0 && rendered.height > 0 ? rendered.width / rendered.height : 9 / 16;
    const viewAspect = viewSize.width / viewSize.height;
    let contentW = viewSize.width;
    let contentH = viewSize.height;
    if (viewAspect > mediaAspect) contentW = viewSize.height * mediaAspect;
    else contentH = viewSize.width / mediaAspect;
    const x = (locationX - (viewSize.width - contentW) / 2) / contentW;
    const y = (locationY - (viewSize.height - contentH) / 2) / contentH;
    if (x < 0 || x > 1 || y < 0 || y > 1) return null;
    return { x, y };
  };

  /** Index of the manual spot under a point, or -1. */
  const spotIndexAt = (x: number, y: number) => {
    const aspect = rendered && rendered.width > 0 ? rendered.height / rendered.width : 16 / 9;
    for (let i = overrides.length - 1; i >= 0; i--) {
      const o = overrides[i];
      if (o.type !== 'spot') continue;
      if (Math.hypot(x - o.x, (y - o.y) * aspect) <= o.r) return i;
    }
    return -1;
  };

  const applyEdits = (next: BlurOverride[]) => {
    setActiveTool('none');
    setOverrides(next);
    renderMedia(next, look);
  };

  const handleViewerPress = async (event: GestureResponderEvent) => {
    if (activeTool === 'none') {
      if (isVideo && rendered) {
        if (player.playing) player.pause();
        else player.play();
      }
      return;
    }
    if (!rendered || !mediaUri || !metaUri || isRendering || isLookingUp) return;
    const point = toMediaPoint(event.nativeEvent.locationX, event.nativeEvent.locationY);
    if (!point) return;

    setIsLookingUp(true);
    try {
      const subject = await GenderBlurCameraModule.findSubjectAtAsync({
        mediaUri,
        metaUri,
        timeMs: isVideo ? Math.round(player.currentTime * 1000) : 0,
        x: point.x,
        y: point.y,
        overrides,
        blurScope: look.scope,
      });

      if (activeTool === 'background') {
        if (!subject || subject.id < 0) {
          Alert.alert('Tap a Person', 'Background blur keeps a detected person sharp. Tap on someone.');
          return;
        }
        // Tapping a kept-sharp person again lets them blend back into the background.
        const isFocused = overrides.some((o) => o.type === 'focus' && o.subjectId === subject.id);
        applyEdits(
          isFocused
            ? overrides.filter((o) => !(o.type === 'focus' && o.subjectId === subject.id))
            : [...overrides, { type: 'focus', subjectId: subject.id }]
        );
        return;
      }

      const wantBlur = activeTool === 'blur';
      if (subject) {
        if (subject.blurred === wantBlur) {
          Alert.alert(
            wantBlur ? 'Already Blurred' : 'Not Blurred',
            wantBlur ? 'This person is already blurred.' : 'This person is not blurred.'
          );
          return;
        }
        applyEdits([
          ...overrides.filter(
            (o) => o.type === 'spot' || o.type === 'focus' || o.subjectId !== subject.id
          ),
          { type: wantBlur ? 'blur' : 'unblur', subjectId: subject.id },
        ]);
      } else if (wantBlur) {
        // Nobody was detected here: blur this spot instead.
        applyEdits([...overrides, { type: 'spot', x: point.x, y: point.y, r: SPOT_RADIUS }]);
      } else {
        const spot = spotIndexAt(point.x, point.y);
        if (spot < 0) {
          Alert.alert('Nothing to Unblur', 'Tap a blurred person, or a blur spot you added.');
          return;
        }
        applyEdits(overrides.filter((_, i) => i !== spot));
      }
    } catch (e: any) {
      Alert.alert('Edit Failed', e?.message ?? 'Could not edit at that point.');
    } finally {
      setIsLookingUp(false);
    }
  };

  const handleUndo = () => {
    if (overrides.length === 0 || isRendering) return;
    const next = overrides.slice(0, -1);
    setOverrides(next);
    renderMedia(next, look);
  };

  /** Type, Strength or Cover changed: render again with the edits so far. */
  const handleChangeLook = (change: Partial<Look>) => {
    if (isRendering) return;
    const next = { ...look, ...change };
    setLook(next);
    renderMedia(overrides, next);
  };

  const handleSave = async () => {
    const uri = renderedUriRef.current;
    if (!uri || isRendering) {
      Alert.alert('Still Processing', 'Wait for the blur to finish applying, then save.');
      return;
    }
    setIsSaving(true);
    try {
      // Only the blurred render reaches the gallery.
      const result = await GenderBlurCameraModule.saveToCameraFolderAsync(uri);
      setLastSavedMedia({ uri: result.galleryUri, kind: isVideo ? 'video' : 'photo' });
      Alert.alert(
        'Saved to Camera Folder',
        `Your ${isVideo ? 'video' : 'photo'} with the privacy blur is in your phone's Camera folder.`,
        [{ text: 'Done', onPress: leave }]
      );
    } catch (e: any) {
      Alert.alert('Save Failed', e?.message ?? 'Could not save to your Camera folder.');
    } finally {
      setIsSaving(false);
    }
  };

  const handleDiscard = () => {
    Alert.alert(
      isVideo ? 'Discard Video' : 'Discard Photo',
      'Unsaved edits and the capture will be deleted.',
      [
        { text: 'Cancel', style: 'cancel' },
        { text: 'Discard', style: 'destructive', onPress: leave },
      ]
    );
  };

  const progressBar = useAnimatedStyle(() => ({ width: `${progress.get() * 100}%` }));
  const showProgress = isRendering || !frameReady;
  const focusCount = overrides.filter((o) => o.type === 'focus').length;
  const badge = isVideo
    ? rendered
      ? `${Math.min(rendered.width, rendered.height)}p`
      : 'Video'
    : 'Photo';

  return (
    <View style={styles.container}>
      {/* Header */}
      <View style={[styles.header, { paddingTop: Math.max(insets.top, 16) }]}>
        <Pressable style={styles.backButton} onPress={handleDiscard} hitSlop={8}>
          <Ionicons name="chevron-back" size={22} color="#FFFFFF" />
        </Pressable>
        <View style={styles.headerTitles}>
          <Text style={styles.headerTitle}>{isVideo ? 'Edit Video' : 'Edit Photo'}</Text>
          <Text style={styles.headerSubtitle}>
            {overrides.length === 0
              ? 'Privacy blur applied'
              : `${overrides.length} ${overrides.length === 1 ? 'edit' : 'edits'}${
                  focusCount ? ' · background blur' : ''
                }`}
          </Text>
        </View>
        <View style={styles.headerBadge}>
          <Ionicons name={isVideo ? 'videocam' : 'image'} size={13} color={ACCENT} />
          <Text style={styles.headerBadgeText}>{badge}</Text>
        </View>
      </View>

      {/* Viewer */}
      <View style={styles.viewer} onLayout={handleLayout}>
        {isVideo ? (
          // Mounted before any source is set, so the decoder always starts with its surface.
          <VideoView
            player={player}
            style={StyleSheet.absoluteFill}
            contentFit="contain"
            allowsPictureInPicture={false}
            nativeControls={false}
            onFirstFrameRender={() => setFrameReady(true)}
          />
        ) : (
          rendered && (
            <Image source={{ uri: rendered.uri }} style={StyleSheet.absoluteFill} resizeMode="contain" />
          )
        )}

        {/* Catches taps above the media, so tap positions are relative to this box. */}
        <Pressable style={StyleSheet.absoluteFill} onPress={handleViewerPress} />

        {showProgress && (
          <Animated.View entering={FadeIn.duration(150)} exiting={FadeOut.duration(200)} style={styles.progressScrim}>
            <View style={styles.progressCard}>
              <Ionicons name="shield-checkmark" size={22} color={ACCENT} />
              <Text style={styles.progressTitle}>Applying privacy blur</Text>
              <View style={styles.progressTrack}>
                <Animated.View style={[styles.progressFill, progressBar]} />
              </View>
              <Text style={styles.progressPercent}>{isRendering ? `${percent}%` : 'Almost there'}</Text>
            </View>
          </Animated.View>
        )}

        {isLookingUp && !isRendering && <View style={styles.lookupScrim} pointerEvents="none" />}

        {renderError && !isRendering && (
          <View style={styles.progressScrim}>
            <View style={styles.progressCard}>
              <Ionicons name="alert-circle" size={26} color="#F87171" />
              <Text style={styles.progressTitle}>{renderError}</Text>
              <Pressable style={styles.retryButton} onPress={() => renderMedia(overrides, look)}>
                <Text style={styles.retryText}>Try Again</Text>
              </Pressable>
            </View>
          </View>
        )}

        {activeTool !== 'none' && (
          <Animated.View entering={FadeInDown.duration(180)} exiting={FadeOutUp.duration(150)} style={styles.hint}>
            <Ionicons name={TOOL_HINTS[activeTool].icon} size={18} color="#FFFFFF" />
            <Text style={styles.hintText}>{TOOL_HINTS[activeTool].text}</Text>
            <Pressable onPress={() => setActiveTool('none')} hitSlop={10} accessibilityLabel="Cancel tool">
              <Ionicons name="close" size={18} color="#E0F2FE" />
            </Pressable>
          </Animated.View>
        )}
      </View>

      {/* Dial */}
      <View style={[styles.controls, { paddingBottom: Math.max(insets.bottom, 18) }]} pointerEvents="box-none">
        <CircularActionDial
          activeTool={activeTool}
          onSelectTool={setActiveTool}
          blurStyle={look.style}
          onChangeStyle={(style) => handleChangeLook({ style })}
          blurRadius={look.radius}
          onChangeRadius={(radius) => handleChangeLook({ radius })}
          blurScope={look.scope}
          onChangeScope={(scope) => handleChangeLook({ scope })}
          canUndo={overrides.length > 0}
          onUndo={handleUndo}
          onSave={handleSave}
          onDiscard={handleDiscard}
          busy={isRendering || isSaving}
        />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#070B12',
  },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    paddingHorizontal: 16,
    paddingBottom: 10,
  },
  backButton: {
    width: 40,
    height: 40,
    borderRadius: 20,
    backgroundColor: 'rgba(148, 163, 184, 0.14)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  headerTitles: {
    flex: 1,
  },
  headerTitle: {
    color: '#FFFFFF',
    fontSize: 18,
    fontWeight: '700',
  },
  headerSubtitle: {
    color: '#94A3B8',
    fontSize: 12,
    fontWeight: '500',
    marginTop: 1,
  },
  headerBadge: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 5,
    paddingHorizontal: 10,
    paddingVertical: 6,
    borderRadius: 12,
    backgroundColor: 'rgba(56, 189, 248, 0.12)',
  },
  headerBadgeText: {
    color: ACCENT,
    fontSize: 12,
    fontWeight: '700',
    letterSpacing: 0.4,
  },
  viewer: {
    flex: 1,
    marginHorizontal: 14,
    marginTop: 4,
    borderRadius: 26,
    overflow: 'hidden',
    backgroundColor: '#000000',
    borderWidth: 1,
    borderColor: 'rgba(148, 163, 184, 0.16)',
  },
  progressScrim: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    alignItems: 'center',
    justifyContent: 'center',
    padding: 28,
    backgroundColor: 'rgba(7, 11, 18, 0.82)',
  },
  progressCard: {
    width: '100%',
    maxWidth: 300,
    alignItems: 'center',
    gap: 12,
    paddingHorizontal: 22,
    paddingVertical: 20,
    borderRadius: 20,
    backgroundColor: 'rgba(17, 24, 39, 0.9)',
    borderWidth: 1,
    borderColor: 'rgba(148, 163, 184, 0.18)',
  },
  progressTitle: {
    color: '#F1F5F9',
    fontSize: 15,
    fontWeight: '600',
    textAlign: 'center',
  },
  progressTrack: {
    width: '100%',
    height: 6,
    borderRadius: 3,
    backgroundColor: 'rgba(148, 163, 184, 0.2)',
    overflow: 'hidden',
  },
  progressFill: {
    height: '100%',
    borderRadius: 3,
    backgroundColor: ACCENT,
  },
  progressPercent: {
    color: '#94A3B8',
    fontSize: 12,
    fontWeight: '600',
    fontVariant: ['tabular-nums'],
  },
  lookupScrim: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    backgroundColor: 'rgba(7, 11, 18, 0.25)',
  },
  retryButton: {
    paddingHorizontal: 18,
    paddingVertical: 9,
    borderRadius: 14,
    backgroundColor: 'rgba(56, 189, 248, 0.18)',
  },
  retryText: {
    color: ACCENT,
    fontWeight: '700',
  },
  hint: {
    position: 'absolute',
    top: 14,
    left: 14,
    right: 14,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    paddingHorizontal: 14,
    paddingVertical: 11,
    borderRadius: 16,
    backgroundColor: 'rgba(14, 165, 233, 0.92)',
  },
  hintText: {
    flex: 1,
    color: '#FFFFFF',
    fontSize: 13,
    fontWeight: '600',
  },
  controls: {
    alignItems: 'center',
    paddingTop: 8,
  },
});
