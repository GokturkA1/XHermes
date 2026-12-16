import React, { useContext } from 'react';
import { Switch, Text, TouchableOpacity, View } from 'react-native';
import { ThemeCtx } from '../theme/theme';

export const SectionHeader = ({ title, subtitle }: { title: string; subtitle?: string }) => {
  const { s } = useContext(ThemeCtx);
  return (
    <View style={s.sectionHeader}>
      <Text style={s.sectionTitle}>{title}</Text>
      {Boolean(subtitle) && <Text style={s.sectionSubtitle}>{subtitle}</Text>}
    </View>
  );
};

export const SettingRow = ({
  title,
  description,
  value,
  onToggle,
  disabled = false,
}: {
  title: string;
  description?: string;
  value: boolean;
  onToggle: (val: boolean) => void;
  disabled?: boolean;
}) => {
  const { C, s } = useContext(ThemeCtx);
  return (
    <TouchableOpacity
      style={[s.settingRow, disabled && { opacity: 0.4 }]}
      activeOpacity={0.65}
      disabled={disabled}
      onPress={() => onToggle(!value)}
    >
      <View style={s.settingTextWrap}>
        <Text style={s.settingTitle}>{title}</Text>
        {Boolean(description) && <Text style={s.settingDesc}>{description}</Text>}
      </View>
      <Switch
        value={value}
        onValueChange={onToggle}
        disabled={disabled}
        trackColor={{ false: C.outlineVar, true: C.primaryContainer }}
        thumbColor={value && !disabled ? C.primary : C.outline}
      />
    </TouchableOpacity>
  );
};

export const Pill = ({
  label,
  selected,
  onPress,
  disabled,
}: {
  label: string;
  selected: boolean;
  onPress: () => void;
  disabled?: boolean;
}) => {
  const { s } = useContext(ThemeCtx);
  return (
    <TouchableOpacity
      style={[s.pill, selected && s.pillSelected, disabled && { opacity: 0.45 }]}
      onPress={onPress}
      disabled={disabled}
      activeOpacity={0.7}
    >
      <Text style={[s.pillText, selected && s.pillTextSelected]} numberOfLines={1}>
        {selected ? `✓ ${label}` : label}
      </Text>
    </TouchableOpacity>
  );
};

export const Divider = () => {
  const { s } = useContext(ThemeCtx);
  return <View style={s.divider} />;
};
