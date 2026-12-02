import { BottomSheet, Column, Host, Picker, Slider, Text } from '@expo/ui';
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

/** Native bottom sheet with the camera's privacy settings (universal; Android has its own). */
export default function SettingsSheet(props: SettingsSheetProps) {
  return (
    <Host colorScheme="dark" style={{ position: 'absolute' }}>
      <BottomSheet isPresented={props.visible} onDismiss={props.onClose} snapPoints={['full']}>
        <Column spacing={18}>
          <Text textStyle={{ fontSize: 22, fontWeight: '700' }}>Privacy settings</Text>
          <Picker selectedValue={props.blurTarget} onValueChange={props.onChangeTarget}>
            {TARGET_OPTIONS.map((o) => (
              <Picker.Item key={o.value} label={`Blur: ${o.label}`} value={o.value} />
            ))}
          </Picker>
          <Picker selectedValue={props.blurScope} onValueChange={props.onChangeScope}>
            {SCOPE_OPTIONS.map((o) => (
              <Picker.Item key={o.value} label={`Cover: ${o.label}`} value={o.value} />
            ))}
          </Picker>
          <Picker selectedValue={props.blurStyle} onValueChange={props.onChangeStyle}>
            {STYLE_OPTIONS.map((o) => (
              <Picker.Item key={o.value} label={`Style: ${o.label}`} value={o.value} />
            ))}
          </Picker>
          <Text>{`Strength · ${strengthLabel(props.blurRadius)}`}</Text>
          <Slider
            value={props.blurRadius}
            min={RADIUS.min}
            max={RADIUS.max}
            step={RADIUS.step}
            onValueChange={(value) => props.onChangeRadius(snap(value, RADIUS.step))}
          />
          <Text>{`Detection · ${sensitivityLabel(props.confidenceThreshold)}`}</Text>
          <Slider
            value={props.confidenceThreshold}
            min={THRESHOLD.min}
            max={THRESHOLD.max}
            step={THRESHOLD.step}
            onValueChange={(value) => props.onChangeThreshold(snap(value, THRESHOLD.step))}
          />
        </Column>
      </BottomSheet>
    </Host>
  );
}
