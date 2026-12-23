import React from 'react';
import { DARK_PALETTE, type ThemePalette } from './palettes';
import { createLayoutStyles } from './styles/layoutStyles';
import { createCardStyles } from './styles/cardStyles';
import { createControlStyles } from './styles/controlStyles';
import { createNavStyles } from './styles/navStyles';

export {
  DARK_PALETTE,
  LIGHT_PALETTE,
  type ThemePalette,
  type ThemeMode,
  type NavLayoutMode,
} from './palettes';

export const createStyles = (C: ThemePalette) => ({
  ...createLayoutStyles(C),
  ...createCardStyles(C),
  ...createControlStyles(C),
  ...createNavStyles(C),
});

export type AppStyles = ReturnType<typeof createStyles>;

export const ThemeCtx = React.createContext<{ C: ThemePalette; s: AppStyles }>({
  C: DARK_PALETTE,
  s: createStyles(DARK_PALETTE),
});
