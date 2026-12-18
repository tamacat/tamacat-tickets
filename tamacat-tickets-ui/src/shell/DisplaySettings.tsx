import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import FormField from '@cloudscape-design/components/form-field';
import Modal from '@cloudscape-design/components/modal';
import SegmentedControl from '@cloudscape-design/components/segmented-control';
import SpaceBetween from '@cloudscape-design/components/space-between';
import Tiles from '@cloudscape-design/components/tiles';
import Toggle from '@cloudscape-design/components/toggle';

import { t } from '../lib/boot';
import {
  currentPrefs,
  DEFAULT_PREFS,
  onPrefsChange,
  savePrefs,
  SWATCHES,
  type DensityId,
  type ModeId,
  type ThemeId,
  type UiPrefs,
} from '../lib/theme';

const THEMES: ThemeId[] = ['tamacat', 'forest', 'sunset', 'slate', 'cloudscape'];

function Swatch({ theme }: { theme: ThemeId }) {
  return (
    <span className="ttkt-swatch" aria-hidden="true">
      {SWATCHES[theme].map((c) => (
        <span key={c} style={{ background: c }} />
      ))}
    </span>
  );
}

/** The display settings (theme, light / dark, density, row colors): applied at once, kept in this browser. */
export function DisplaySettings({ visible, onDismiss }: { visible: boolean; onDismiss: () => void }) {
  const [prefs, setPrefs] = useState<UiPrefs>(currentPrefs());
  useEffect(() => onPrefsChange(setPrefs), []);
  const set = (p: Partial<UiPrefs>) => savePrefs({ ...prefs, ...p });

  return (
    <Modal
      visible={visible}
      onDismiss={onDismiss}
      header={t('display.title')}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={() => savePrefs({ ...DEFAULT_PREFS })}>
              {t('display.reset')}
            </Button>
            <Button variant="primary" onClick={onDismiss}>
              {t('display.close')}
            </Button>
          </SpaceBetween>
        </Box>
      }
    >
      <SpaceBetween size="l">
        <FormField label={t('display.theme')}>
          <Tiles
            columns={3}
            value={prefs.theme}
            onChange={(e) => set({ theme: e.detail.value as ThemeId })}
            items={THEMES.map((id) => ({
              value: id,
              label: t(`display.theme.${id}`),
              description: t(`display.theme.${id}.description`),
              image: <Swatch theme={id} />,
            }))}
          />
        </FormField>
        <FormField label={t('display.mode')}>
          <SegmentedControl
            selectedId={prefs.mode}
            onChange={(e) => set({ mode: e.detail.selectedId as ModeId })}
            options={(['system', 'light', 'dark'] as ModeId[]).map((id) => ({ id, text: t(`display.mode.${id}`) }))}
          />
        </FormField>
        <FormField label={t('display.density')}>
          <SegmentedControl
            selectedId={prefs.density}
            onChange={(e) => set({ density: e.detail.selectedId as DensityId })}
            options={(['comfortable', 'compact'] as DensityId[]).map((id) => ({ id, text: t(`display.density.${id}`) }))}
          />
        </FormField>
        <FormField label={t('display.rows')} description={t('display.rows.description')}>
          <Toggle checked={prefs.rowColors} onChange={(e) => set({ rowColors: e.detail.checked })}>
            {t('display.rows.on')}
          </Toggle>
        </FormField>
        <Box variant="small" color="text-body-secondary">
          {t('display.note')}
        </Box>
      </SpaceBetween>
    </Modal>
  );
}
