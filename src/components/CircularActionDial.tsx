import React, { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import Animated, {
  Easing,
  FadeIn,
  FadeOut,
  cancelAnimation,
  useAnimatedStyle,
  useSharedValue,
  withDelay,
  withRepeat,
  withSpring,
  withTiming,
  type SharedValue,
} from 'react-native-reanimated';
import { Ionicons } from '@expo/vector-icons';
import type { BlurScope, BlurStyle } from '@/../modules/gender-blur-camera';
import { strengthLabel } from '@/components/SettingsSheet.types';

/** What a tap on the photo or video does. */
export type EditorTool = 'none' | 'background' | 'blur' | 'unblur';

type IconName = React.ComponentProps<typeof Ionicons>['name'];
type Menu = 'blur' | 'type' | 'strength' | 'cover';

interface CircularActionDialProps {
  activeTool: EditorTool;
  onSelectTool: (tool: EditorTool) => void;
  blurStyle: BlurStyle;
  onChangeStyle: (style: BlurStyle) => void;
  /** 15 (light) to 40 (heavy), as in the camera settings. */
  blurRadius: number;
  onChangeRadius: (radius: number) => void;
  blurScope: BlurScope;
  onChangeScope: (scope: BlurScope) => void;
  canUndo: boolean;
  onUndo: () => void;
  onSave: () => void;
  onDiscard: () => void;
  /** Rendering or saving: the centre turns into a spinner and the dial waits. */
  busy: boolean;
}

const ACCENT = '#38BDF8';
// The dial, its six buttons and the Save hub.
const DIAL = 180;
const NODE = 44;
const HUB = 62;
const NODE_RADIUS = DIAL / 2 - 5 - NODE / 2;
// Submenu options open on an outer orbit above the dial.
const OPTION = 46;
const ORBIT = DIAL / 2 + 32;
/** Room above the dial's centre for the submenu, so nothing covers the preview. */
const TOP_SPACE = ORBIT + OPTION / 2 + 8;
const HEIGHT = TOP_SPACE + DIAL / 2 + 4;

const TOP = -90;
/** Where each button rests on the dial (degrees; 0 = right, -90 = top). Menus sit on the upper arc. */
const HOME = { cover: -150, blur: -90, type: -30, strength: 30, discard: 90, undo: 150 } as const;
const MENUS: Menu[] = ['blur', 'type', 'strength', 'cover'];

interface Choice<T> {
  value: T;
  label: string;
  /** Where the option settles on the orbit, with its menu's button at the top. */
  angle: number;
  icon?: IconName;
  /** Strength bars (1-3) in place of an icon. */
  level?: number;
}

const TOOLS: Choice<Exclude<EditorTool, 'none'>>[] = [
  { value: 'background', label: 'BG', icon: 'aperture-outline', angle: -136 },
  { value: 'blur', label: 'Blur', icon: 'add-circle-outline', angle: -90 },
  { value: 'unblur', label: 'Unblur', icon: 'eye-outline', angle: -44 },
];
const STYLES: Choice<BlurStyle>[] = [
  { value: 'gaussian', label: 'Smooth', icon: 'water-outline', angle: -114 },
  { value: 'mosaic', label: 'Mosaic', icon: 'grid-outline', angle: -66 },
];
/** Blur radius presets; the labels match the camera settings' strength labels. */
const STRENGTHS: Choice<number>[] = [
  { value: 15, label: 'Light', level: 1, angle: -136 },
  { value: 25, label: 'Medium', level: 2, angle: -90 },
  { value: 40, label: 'Heavy', level: 3, angle: -44 },
];
const COVERS: Choice<BlurScope>[] = [
  { value: 'face_only', label: 'Face', icon: 'happy-outline', angle: -114 },
  { value: 'full_body', label: 'Body', icon: 'body-outline', angle: -66 },
];

// Motion. The ring turns with an ease-out. A menu's options unfold as its button comes within
// APPROACH degrees of the top, tied to the ring's position rather than a timer, so they are out
// the moment it lands.
const FOLD_MS = 110;
const APPROACH = 35;
/** The unfolding overshoots a little as the button lands (back-out easing). */
const BACK = 1.3;
const OPEN_SPRING = { damping: 18, stiffness: 260, mass: 0.8 };
/** Later options set off this much (of the unfolding) after the one before. */
const STAGGER = 0.08;
const turnMs = (degrees: number) => (degrees < 0.5 ? 0 : 90 + degrees * 0.8);

/** [to], or the same angle whole turns away, reached the short way round from [from]. */
function shortTurn(from: number, to: number) {
  return from + ((((to - from) % 360) + 540) % 360) - 180;
}

/**
 * How far a menu's options are out (0 folded into the button, 1 in place): its open state,
 * scaled by how near its button is to the top.
 */
function unfold(open: number, buttonAngle: number) {
  'worklet';
  const off = Math.abs(((((buttonAngle - TOP) % 360) + 540) % 360) - 180);
  const d = Math.min(1, off / APPROACH);
  return open * (1 + BACK * d * d - (BACK + 1) * d * d * d);
}

export function CircularActionDial({
  activeTool,
  onSelectTool,
  blurStyle,
  onChangeStyle,
  blurRadius,
  onChangeRadius,
  blurScope,
  onChangeScope,
  canUndo,
  onUndo,
  onSave,
  onDiscard,
  busy,
}: CircularActionDialProps) {
  // The open menu; how far the ring of buttons has turned (degrees), so that menu's button sits
  // at the top; and how far each menu's options have swung out (0 folded, 1 open).
  const [menu, setMenu] = useState<Menu | null>(null);
  const turn = useSharedValue(0);
  const blurOpen = useSharedValue(0);
  const typeOpen = useSharedValue(0);
  const strengthOpen = useSharedValue(0);
  const coverOpen = useSharedValue(0);
  const opens: Record<Menu, SharedValue<number>> = {
    blur: blurOpen,
    type: typeOpen,
    strength: strengthOpen,
    cover: coverOpen,
  };
  const wasBusy = useRef(busy);

  /** Turns [next]'s button to the top, its options unfolding as it lands; folds any other menu. */
  const select = (next: Menu) => {
    setMenu(next);
    const from = turn.get();
    const goal = shortTurn(from, TOP - HOME[next]);
    for (const m of MENUS) if (m !== next) opens[m].set(withTiming(0, { duration: FOLD_MS }));
    turn.set(withTiming(goal, { duration: turnMs(Math.abs(goal - from)), easing: Easing.out(Easing.cubic) }));
    opens[next].set(withSpring(1, OPEN_SPRING));
  };

  /** Folds the options back into their button and turns the ring home. */
  const close = () => {
    setMenu(null);
    for (const m of MENUS) opens[m].set(withTiming(0, { duration: FOLD_MS }));
    const from = turn.get();
    const goal = shortTurn(from, 0);
    turn.set(
      withDelay(
        FOLD_MS / 2,
        withTiming(goal, { duration: turnMs(Math.abs(goal - from)), easing: Easing.inOut(Easing.cubic) })
      )
    );
  };

  const toggle = (target: Menu) => (menu === target ? close() : select(target));

  // Work started: fold everything away.
  useEffect(() => {
    const started = busy && !wasBusy.current;
    wasBusy.current = busy;
    if (started) close();
  });

  const toolInfo = TOOLS.find((t) => t.value === activeTool);
  const styleInfo = STYLES.find((s) => s.value === blurStyle) ?? STYLES[0];
  const strengthInfo = STRENGTHS.find((s) => s.label === strengthLabel(blurRadius)) ?? STRENGTHS[1];
  const coverInfo = COVERS.find((c) => c.value === blurScope) ?? COVERS[1];

  const orbitStyle = useAnimatedStyle(() => {
    const t = turn.get();
    const shown = Math.min(
      1,
      Math.max(
        unfold(blurOpen.get(), HOME.blur + t),
        unfold(typeOpen.get(), HOME.type + t),
        unfold(strengthOpen.get(), HOME.strength + t),
        unfold(coverOpen.get(), HOME.cover + t)
      )
    );
    return { opacity: shown * 0.9, transform: [{ scale: 0.82 + 0.18 * shown }] };
  });

  return (
    <View style={styles.container} pointerEvents="box-none">
      {/* Taps outside the open menu close it. */}
      {menu && <Pressable style={StyleSheet.absoluteFill} onPress={close} />}

      {/* Faint orbit the options travel along. */}
      <Animated.View pointerEvents="none" style={[styles.orbit, orbitStyle]} />

      <View style={styles.dial}>
        <DialNode
          turn={turn}
          home={HOME.cover}
          icon={coverInfo.icon}
          label="Cover"
          highlighted={menu === 'cover'}
          disabled={busy}
          onPress={() => toggle('cover')}
          accessibilityLabel="Blur cover: face or whole body"
        />
        <DialNode
          turn={turn}
          home={HOME.blur}
          icon={toolInfo?.icon ?? 'color-filter-outline'}
          label={toolInfo?.label ?? 'Blur'}
          highlighted={menu === 'blur' || activeTool !== 'none'}
          disabled={busy}
          onPress={() => toggle('blur')}
          accessibilityLabel="Blur tools"
        />
        <DialNode
          turn={turn}
          home={HOME.type}
          icon={styleInfo.icon}
          label="Type"
          highlighted={menu === 'type'}
          disabled={busy}
          onPress={() => toggle('type')}
          accessibilityLabel="Blur type"
        />
        <DialNode
          turn={turn}
          home={HOME.strength}
          level={strengthInfo.level}
          label="Strength"
          highlighted={menu === 'strength'}
          disabled={busy}
          onPress={() => toggle('strength')}
          accessibilityLabel="Blur strength"
        />
        <DialNode
          turn={turn}
          home={HOME.discard}
          icon="trash-outline"
          label="Discard"
          tint="#F87171"
          disabled={busy || menu !== null}
          onPress={onDiscard}
          accessibilityLabel="Discard"
        />
        <DialNode
          turn={turn}
          home={HOME.undo}
          icon="arrow-undo-outline"
          label="Undo"
          disabled={busy || !canUndo || menu !== null}
          onPress={onUndo}
          accessibilityLabel="Undo last edit"
        />
        <SaveHub busy={busy} onPress={onSave} />
      </View>

      {/* Every menu's options stay mounted, so they open on the UI thread the moment their
          button lands; only the open menu's options take taps. */}
      {TOOLS.map((c, i) => (
        <OrbitOption
          key={c.value}
          choice={c}
          index={i}
          open={blurOpen}
          turn={turn}
          home={HOME.blur}
          active={menu === 'blur'}
          selected={activeTool === c.value}
          onPress={() => {
            onSelectTool(activeTool === c.value ? 'none' : c.value);
            close();
          }}
        />
      ))}
      {STYLES.map((c, i) => (
        <OrbitOption
          key={c.value}
          choice={c}
          index={i}
          open={typeOpen}
          turn={turn}
          home={HOME.type}
          active={menu === 'type'}
          selected={blurStyle === c.value}
          onPress={() => {
            if (c.value !== blurStyle) onChangeStyle(c.value);
            close();
          }}
        />
      ))}
      {STRENGTHS.map((c, i) => (
        <OrbitOption
          key={c.value}
          choice={c}
          index={i}
          open={strengthOpen}
          turn={turn}
          home={HOME.strength}
          active={menu === 'strength'}
          selected={strengthInfo.value === c.value}
          onPress={() => {
            if (c.value !== strengthInfo.value) onChangeRadius(c.value);
            close();
          }}
        />
      ))}
      {COVERS.map((c, i) => (
        <OrbitOption
          key={c.value}
          choice={c}
          index={i}
          open={coverOpen}
          turn={turn}
          home={HOME.cover}
          active={menu === 'cover'}
          selected={blurScope === c.value}
          onPress={() => {
            if (c.value !== blurScope) onChangeScope(c.value);
            close();
          }}
        />
      ))}
    </View>
  );
}

/** An icon, or strength bars when [level] is set. */
function Glyph({ icon, level, color }: { icon?: IconName; level?: number; color: string }) {
  if (level === undefined) return <Ionicons name={icon ?? 'ellipse-outline'} size={18} color={color} />;
  return (
    <View style={styles.bars}>
      {[1, 2, 3].map((bar) => (
        <View
          key={bar}
          style={[styles.bar, { height: 3 + bar * 4, backgroundColor: bar <= level ? color : 'rgba(148, 163, 184, 0.3)' }]}
        />
      ))}
    </View>
  );
}

/** A dial button. It rides the turning ring but stays upright. */
function DialNode({
  turn,
  home,
  icon,
  level,
  label,
  highlighted = false,
  disabled = false,
  tint = '#E2E8F0',
  onPress,
  accessibilityLabel,
}: {
  turn: SharedValue<number>;
  home: number;
  icon?: IconName;
  level?: number;
  label: string;
  highlighted?: boolean;
  disabled?: boolean;
  tint?: string;
  onPress: () => void;
  accessibilityLabel: string;
}) {
  const position = useAnimatedStyle(() => {
    const angle = ((home + turn.get()) * Math.PI) / 180;
    return {
      transform: [{ translateX: Math.cos(angle) * NODE_RADIUS }, { translateY: Math.sin(angle) * NODE_RADIUS }],
    };
  });
  const color = highlighted ? ACCENT : tint;
  return (
    <Animated.View style={[styles.nodeSlot, position]}>
      <Pressable
        style={({ pressed }) => [
          styles.node,
          highlighted && styles.nodeHighlighted,
          pressed && !disabled && styles.pressed,
          disabled && styles.disabled,
        ]}
        onPress={onPress}
        disabled={disabled}
        hitSlop={4}
        accessibilityRole="button"
        accessibilityLabel={accessibilityLabel}>
        <Glyph icon={icon} level={level} color={color} />
        <Text style={[styles.nodeLabel, { color }]} numberOfLines={1}>
          {label}
        </Text>
      </Pressable>
    </Animated.View>
  );
}

/**
 * A submenu option. It belongs to its menu's button and travels with it as the ring turns:
 * opening, it sets off from the button and swings along the circle to its place on the outer
 * orbit; folding, it goes back into the button.
 */
function OrbitOption({
  choice,
  index,
  open,
  turn,
  home,
  active,
  selected,
  onPress,
}: {
  choice: Choice<unknown>;
  index: number;
  open: SharedValue<number>;
  turn: SharedValue<number>;
  home: number;
  active: boolean;
  selected: boolean;
  onPress: () => void;
}) {
  const { angle } = choice;
  const motion = useAnimatedStyle(() => {
    const from = home + turn.get();
    const delay = index * STAGGER;
    // 0 in the button, 1 in place (a little over while it overshoots).
    const t = Math.max(0, (unfold(open.get(), from) - delay) / (1 - delay));
    const a = ((from + (angle - TOP) * t) * Math.PI) / 180;
    const r = NODE_RADIUS + (ORBIT - NODE_RADIUS) * t;
    return {
      opacity: Math.min(1, t * 1.6),
      transform: [
        { translateX: Math.cos(a) * r },
        { translateY: Math.sin(a) * r },
        { scale: 0.45 + 0.55 * Math.min(1, t) },
      ],
    };
  });

  return (
    <Animated.View style={[styles.option, motion]} pointerEvents={active ? 'auto' : 'none'}>
      <Pressable
        style={({ pressed }) => [styles.optionButton, selected && styles.optionSelected, pressed && styles.pressed]}
        // Ignore taps while it is still on its way out (it sits on its moving button until then).
        onPress={() => {
          if (unfold(open.get(), home + turn.get()) > 0.6) onPress();
        }}
        hitSlop={4}
        accessibilityRole="button"
        accessibilityLabel={choice.label}
        accessibilityState={{ selected }}>
        <Glyph icon={choice.icon} level={choice.level} color={selected ? '#FFFFFF' : '#E2E8F0'} />
        <Text style={[styles.optionLabel, selected && styles.optionLabelSelected]}>{choice.label}</Text>
      </Pressable>
    </Animated.View>
  );
}

/** The centre: Save, or a spinning ring while the edit is applied or saved. */
function SaveHub({ busy, onPress }: { busy: boolean; onPress: () => void }) {
  const rotation = useSharedValue(0);

  useEffect(() => {
    if (busy) {
      rotation.set(0);
      rotation.set(withRepeat(withTiming(360, { duration: 850, easing: Easing.linear }), -1));
    } else {
      cancelAnimation(rotation);
    }
  }, [busy, rotation]);

  const spin = useAnimatedStyle(() => ({ transform: [{ rotate: `${rotation.get()}deg` }] }));

  return (
    <Pressable
      style={({ pressed }) => [styles.hub, busy && styles.hubBusy, pressed && !busy && styles.pressed]}
      onPress={onPress}
      disabled={busy}
      accessibilityRole="button"
      accessibilityLabel={busy ? 'Working' : 'Save to Camera folder'}
      accessibilityState={{ busy }}>
      {busy ? (
        <Animated.View
          key="spinner"
          entering={FadeIn.duration(150)}
          exiting={FadeOut.duration(120)}
          style={[styles.spinner, spin]}
        />
      ) : (
        <Animated.View key="save" entering={FadeIn.duration(180)} style={styles.hubContent}>
          <Ionicons name="checkmark-done" size={22} color="#FFFFFF" />
          <Text style={styles.hubText}>SAVE</Text>
        </Animated.View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  container: {
    width: '100%',
    height: HEIGHT,
  },
  orbit: {
    position: 'absolute',
    left: '50%',
    marginLeft: -ORBIT,
    top: TOP_SPACE - ORBIT,
    width: ORBIT * 2,
    height: ORBIT * 2,
    borderRadius: ORBIT,
    borderWidth: 1,
    borderColor: 'rgba(56, 189, 248, 0.22)',
    borderStyle: 'dashed',
  },
  dial: {
    position: 'absolute',
    left: '50%',
    marginLeft: -DIAL / 2,
    top: TOP_SPACE - DIAL / 2,
    width: DIAL,
    height: DIAL,
    borderRadius: DIAL / 2,
    backgroundColor: 'rgba(15, 23, 36, 0.94)',
    borderWidth: 1,
    borderColor: 'rgba(148, 163, 184, 0.22)',
    alignItems: 'center',
    justifyContent: 'center',
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 10 },
    shadowOpacity: 0.45,
    shadowRadius: 20,
    elevation: 10,
  },
  nodeSlot: {
    // Placed on the dial's centre; the ring's turn moves it round the circle.
    position: 'absolute',
    left: DIAL / 2 - NODE / 2,
    top: DIAL / 2 - NODE / 2,
    width: NODE,
    height: NODE,
  },
  node: {
    width: NODE,
    height: NODE,
    borderRadius: NODE / 2,
    backgroundColor: 'rgba(30, 41, 59, 0.92)',
    borderWidth: 1,
    borderColor: 'rgba(148, 163, 184, 0.25)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  nodeHighlighted: {
    backgroundColor: 'rgba(14, 165, 233, 0.18)',
    borderColor: ACCENT,
  },
  nodeLabel: {
    fontSize: 9,
    fontWeight: '700',
    letterSpacing: 0.1,
    marginTop: 1,
  },
  bars: {
    height: 18,
    flexDirection: 'row',
    alignItems: 'flex-end',
    justifyContent: 'center',
    gap: 2.5,
    paddingBottom: 2,
  },
  bar: {
    width: 4,
    borderRadius: 2,
  },
  pressed: {
    transform: [{ scale: 0.94 }],
    opacity: 0.85,
  },
  disabled: {
    opacity: 0.35,
  },
  hub: {
    width: HUB,
    height: HUB,
    borderRadius: HUB / 2,
    backgroundColor: '#0EA5E9',
    alignItems: 'center',
    justifyContent: 'center',
    shadowColor: '#0EA5E9',
    shadowOffset: { width: 0, height: 5 },
    shadowOpacity: 0.5,
    shadowRadius: 12,
    elevation: 8,
  },
  hubBusy: {
    backgroundColor: '#13202F',
    shadowOpacity: 0,
    elevation: 0,
  },
  hubContent: {
    alignItems: 'center',
    justifyContent: 'center',
  },
  hubText: {
    color: '#FFFFFF',
    fontSize: 10,
    fontWeight: '800',
    letterSpacing: 1,
  },
  spinner: {
    width: HUB - 10,
    height: HUB - 10,
    borderRadius: (HUB - 10) / 2,
    borderWidth: 4,
    borderColor: 'rgba(56, 189, 248, 0.15)',
    borderTopColor: ACCENT,
    borderRightColor: ACCENT,
  },
  option: {
    // Placed on the dial's centre; the motion style moves it out along the orbit.
    position: 'absolute',
    left: '50%',
    marginLeft: -OPTION / 2,
    top: TOP_SPACE - OPTION / 2,
    width: OPTION,
    height: OPTION,
  },
  optionButton: {
    width: OPTION,
    height: OPTION,
    borderRadius: OPTION / 2,
    backgroundColor: 'rgba(15, 23, 36, 0.96)',
    borderWidth: 1,
    borderColor: 'rgba(56, 189, 248, 0.45)',
    alignItems: 'center',
    justifyContent: 'center',
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.4,
    shadowRadius: 8,
    elevation: 9,
  },
  optionSelected: {
    backgroundColor: '#0EA5E9',
    borderColor: '#7DD3FC',
  },
  optionLabel: {
    color: '#CBD5E1',
    fontSize: 9,
    fontWeight: '700',
    marginTop: 1,
  },
  optionLabelSelected: {
    color: '#FFFFFF',
  },
});

export default CircularActionDial;
