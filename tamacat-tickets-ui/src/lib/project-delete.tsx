import { useState } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import FormField from '@cloudscape-design/components/form-field';
import Input from '@cloudscape-design/components/input';
import Modal from '@cloudscape-design/components/modal';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { useSudo } from '../admin/common';
import { api } from './api';
import { t } from './boot';

/**
 * Redmine's project deletion confirmation (projects/destroy): the identifier must be typed; the
 * project and its subprojects are then scheduled for deletion and deleted in the background.
 */
export function DeleteProjectModal({
  project,
  subprojects,
  onClose,
  onDeleted,
  onError,
}: {
  project: { identifier: string; name: string } | null;
  subprojects: string[];
  onClose: () => void;
  onDeleted: (admin: boolean) => void;
  onError: (e: unknown) => void;
}) {
  const [confirm, setConfirm] = useState('');
  const [busy, setBusy] = useState(false);
  const { withSudo, modal } = useSudo(onError);

  const close = () => {
    setConfirm('');
    onClose();
  };

  const destroy = () => {
    if (!project) return;
    setBusy(true);
    withSudo((pw) =>
      api
        .del<{ admin: boolean }>(`/api/projects/${encodeURIComponent(project.identifier)}`, { confirm, password: pw ?? null })
        .then((r) => {
          setConfirm('');
          onDeleted(r.admin);
        }),
    )
      .catch(onError)
      .finally(() => setBusy(false));
  };

  return (
    <>
      <Modal
        visible={project !== null}
        header={t('project.delete')}
        onDismiss={close}
        footer={
          <Box float="right">
            <SpaceBetween direction="horizontal" size="xs">
              <Button variant="link" onClick={close}>
                {t('common.cancel')}
              </Button>
              <Button variant="primary" loading={busy} disabled={!project || confirm !== project.identifier} onClick={destroy}>
                {t('common.delete')}
              </Button>
            </SpaceBetween>
          </Box>
        }
      >
        {project && (
          <SpaceBetween size="m">
            <Alert type="warning">{t('project.deleteConfirm', { name: project.name })}</Alert>
            {subprojects.length > 0 && <Box>{t('project.deleteSubprojects', { names: subprojects.join(', ') })}</Box>}
            <FormField label={t('project.deleteIdentifier', { identifier: project.identifier })}>
              <Input
                value={confirm}
                onChange={(e) => setConfirm(e.detail.value)}
                onKeyDown={(e) => {
                  if (e.detail.key === 'Enter' && confirm === project.identifier) destroy();
                }}
              />
            </FormField>
          </SpaceBetween>
        )}
      </Modal>
      {modal}
    </>
  );
}
