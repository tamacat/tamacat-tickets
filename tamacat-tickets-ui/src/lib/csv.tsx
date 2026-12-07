import { useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Checkbox from '@cloudscape-design/components/checkbox';
import FormField from '@cloudscape-design/components/form-field';
import Modal from '@cloudscape-design/components/modal';
import RadioGroup from '@cloudscape-design/components/radio-group';
import Select from '@cloudscape-design/components/select';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { boot, t, url } from './boot';

/**
 * The CSV export options (Redmine's "CSV export options" dialog, T-210): the selected columns or
 * all of them, the description and the last notes (issues), the encoding and the field separator.
 * The file comes from {@code path} with the list's parameters.
 */
export function CsvExportModal(props: {
  visible: boolean;
  onDismiss: () => void;
  /** /api/issues/csv or /api/time_entries/csv */
  path: string;
  /** the list's query parameters (filters, sort, project, query_id) */
  params: URLSearchParams;
  /** the columns the list shows */
  columns: string[];
  /** offer the description and the last notes (the issue list) */
  blocks?: boolean;
  /** shown when the export is cut at issues_export_limit */
  limitNotice?: string;
}) {
  const [all, setAll] = useState('selected');
  const [description, setDescription] = useState(false);
  const [lastNotes, setLastNotes] = useState(false);
  const localEncoding = boot.locale === 'ja' ? 'CP932' : 'ISO-8859-1';
  const [encoding, setEncoding] = useState('UTF-8');
  const [separator, setSeparator] = useState(',');

  const exportCsv = () => {
    const p = new URLSearchParams(props.params);
    ['page', 'per_page', 'c[]', 'encoding', 'field_separator'].forEach((k) => p.delete(k));
    if (all === 'all') {
      p.append('c[]', 'all_inline');
    } else {
      props.columns.forEach((c) => p.append('c[]', c));
    }
    if (props.blocks && description) p.append('c[]', 'description');
    if (props.blocks && lastNotes) p.append('c[]', 'last_notes');
    p.set('encoding', encoding);
    p.set('field_separator', separator);
    window.location.href = url(`${props.path}?${p.toString()}`);
    props.onDismiss();
  };

  const encodings = ['UTF-8', localEncoding].map((v) => ({ value: v, label: v }));
  const separators = [
    { value: ',', label: t('csv.comma') },
    { value: ';', label: t('csv.semicolon') },
  ];
  return (
    <Modal
      visible={props.visible}
      onDismiss={props.onDismiss}
      header={t('csv.title')}
      footer={
        <Box float="right">
          <SpaceBetween direction="horizontal" size="xs">
            <Button variant="link" onClick={props.onDismiss}>
              {t('common.cancel')}
            </Button>
            <Button variant="primary" onClick={exportCsv}>
              {t('csv.export')}
            </Button>
          </SpaceBetween>
        </Box>
      }
    >
      <SpaceBetween size="m">
        <RadioGroup
          value={all}
          onChange={(e) => setAll(e.detail.value)}
          items={[
            { value: 'selected', label: t('csv.selectedColumns') },
            { value: 'all', label: t('csv.allColumns') },
          ]}
        />
        {props.blocks && (
          <SpaceBetween direction="horizontal" size="l">
            <Checkbox checked={description} onChange={(e) => setDescription(e.detail.checked)}>
              {t('field.description')}
            </Checkbox>
            <Checkbox checked={lastNotes} onChange={(e) => setLastNotes(e.detail.checked)}>
              {t('csv.lastNotes')}
            </Checkbox>
          </SpaceBetween>
        )}
        <FormField label={t('csv.encoding')}>
          <Select
            selectedOption={encodings.find((o) => o.value === encoding) ?? encodings[0]}
            options={encodings}
            onChange={(e) => setEncoding(e.detail.selectedOption.value ?? 'UTF-8')}
          />
        </FormField>
        <FormField label={t('csv.separator')}>
          <Select
            selectedOption={separators.find((o) => o.value === separator) ?? separators[0]}
            options={separators}
            onChange={(e) => setSeparator(e.detail.selectedOption.value ?? ',')}
          />
        </FormField>
        {props.limitNotice && <Box color="text-status-warning">{props.limitNotice}</Box>}
      </SpaceBetween>
    </Modal>
  );
}
