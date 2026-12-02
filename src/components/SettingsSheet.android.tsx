import { useEffect, useRef, useState } from 'react';
import { Host } from '@expo/ui';
import {
  Column,
  ModalBottomSheet,
  type ModalBottomSheetRef,
  SegmentedButton,
  SingleChoiceSegmentedButtonRow,
  Slider,
  Text,
} from '@expo/ui/jetpack-compose';
import { fillMaxWidth, padding } from '@expo/ui/jetpack-compose/modifiers';
import {
  RADIUS,
  SCOPE_OPTIONS,
  STYLE_OPTIONS,
  TARGET_OPTIONS,
  THRESHOLD,
  sensitivityLabel,
  snap,
  strengthLabel,
  type SettingsSheetProps,
} from './SettingsSheet.types';

const ACCENT = '#38BDF8';
const SHEET = '#0F1622';
const MUTED = '#94A3B8';

const segmentColors = {
  activeContainerColor: '#0EA5E9',
  activeContentColor: '#FFFFFF',
  activeBorderColor: '#0EA5E9',
  inactiveContainerColor: '#161F2C',
  inactiveContentColor: '#CBD5E1',
  inactiveBorderColor: '#2A3646',
};

const sliderColors = {
  thumbColor: ACCENT,
  activeTrackColor: ACCENT,
  inactiveTrackColor: '#2A3646',
  activeTickColor: '#0F1622',
  inactiveTickColor: '#475569',
};

/** Native Material 3 bottom sheet with the camera's privacy settings. */
export default function SettingsSheet(props: SettingsSheetProps) {
  const { visible, onClose } = props;
  const sheetRef = useRef<ModalBottomSheetRef>(null);
  const [mounted, setMounted] = useState(visible);

  // Stay mounted until the dismiss animation has finished.
  useEffect(() => {
    if (visible) {
      setMounted(true);
      return;
    }
    let cancelled = false;
    const sheet = sheetRef.current;
    if (!sheet) {
      setMounted(false);
      return;
    }
    sheet.hide().then(() => {
      if (!cancelled) setMounted(false);
    });
    return () => {
      cancelled = true;
    };
  }, [visible]);

  if (!mounted) return null;

  return (
    <Host colorScheme="dark" seedColor={ACCENT} style={{ position: 'absolute' }} pointerEvents="none">
      <ModalBottomSheet
        ref={sheetRef}
        onDismissRequest={onClose}
        containerColor={SHEET}
        contentColor="#F1F5F9"
        skipPartiallyExpanded>
        <Column verticalArrangement={{ spacedBy: 22 }} modifiers={[fillMaxWidth(), padding(24, 0, 24, 36)]}>
          <Column verticalArrangement={{ spacedBy: 4 }}>
            <Text style={{ typography: 'titleLarge', fontWeight: '700' }}>Privacy settings</Text>
            <Text color={MUTED} style={{ typography: 'bodyMedium' }}>
              Changes apply to the camera right away.
            </Text>
          </Column>

          <Section title="Blur">
            <Choice options={TARGET_OPTIONS} value={props.blurTarget} onChange={props.onChangeTarget} />
          </Section>

          <Section title="Cover">
            <Choice options={SCOPE_OPTIONS} value={props.blurScope} onChange={props.onChangeScope} />
          </Section>

          <Section title="Style">
            <Choice options={STYLE_OPTIONS} value={props.blurStyle} onChange={props.onChangeStyle} />
          </Section>

          <Section title={`Strength · ${strengthLabel(props.blurRadius)}`}>
            <Slider
              value={props.blurRadius}
              min={RADIUS.min}
              max={RADIUS.max}
              steps={(RADIUS.max - RADIUS.min) / RADIUS.step - 1}
              colors={sliderColors}
              onValueChange={(value) => props.onChangeRadius(snap(value, RADIUS.step))}
            />
          </Section>

          <Section
            title={`Detection · ${sensitivityLabel(props.confidenceThreshold)} (${Math.round(
              props.confidenceThreshold * 100
            )}%)`}
            caption="Higher keeps people blurred until the app is more sure who they are.">
            <Slider
              value={props.confidenceThreshold}
              min={THRESHOLD.min}
              max={THRESHOLD.max}
              steps={Math.round((THRESHOLD.max - THRESHOLD.min) / THRESHOLD.step) - 1}
              colors={sliderColors}
              onValueChange={(value) => props.onChangeThreshold(snap(value, THRESHOLD.step))}
            />
          </Section>
        </Column>
      </ModalBottomSheet>
    </Host>
  );
}

function Section({ title, caption, children }: { title: string; caption?: string; children: React.ReactNode }) {
  return (
    <Column verticalArrangement={{ spacedBy: 10 }} modifiers={[fillMaxWidth()]}>
      <Text color={MUTED} style={{ typography: 'labelLarge', fontWeight: '600', letterSpacing: 0.6 }}>
        {title.toUpperCase()}
      </Text>
      {children}
      {caption ? (
        <Text color="#64748B" style={{ typography: 'bodySmall' }}>
          {caption}
        </Text>
      ) : null}
    </Column>
  );
}

function Choice<T extends string>({
  options,
  value,
  onChange,
}: {
  options: { value: T; label: string }[];
  value: T;
  onChange: (value: T) => void;
}) {
  return (
    <SingleChoiceSegmentedButtonRow modifiers={[fillMaxWidth()]}>
      {options.map((option) => (
        <SegmentedButton
          key={option.value}
          selected={option.value === value}
          onClick={() => onChange(option.value)}
          colors={segmentColors}>
          <SegmentedButton.Label>
            <Text>{option.label}</Text>
          </SegmentedButton.Label>
        </SegmentedButton>
      ))}
    </SingleChoiceSegmentedButtonRow>
  );
}
