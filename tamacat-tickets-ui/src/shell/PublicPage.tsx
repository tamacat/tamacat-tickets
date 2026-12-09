import type { ReactNode } from 'react';
import Alert from '@cloudscape-design/components/alert';
import Box from '@cloudscape-design/components/box';
import Grid from '@cloudscape-design/components/grid';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { boot, t, url } from '../lib/boot';

/** The frame of the pages for signed-out users (T-304): the title, the server's message, a way back to the sign-in page. */
export function PublicPage(props: { children: ReactNode; back?: boolean }) {
  return (
    <Box padding={{ top: 'xxxl', horizontal: 'l' }}>
      <Grid gridDefinition={[{ colspan: { default: 12, s: 6 }, offset: { default: 0, s: 3 } }]}>
        <SpaceBetween size="l">
          <Header variant="h1">{t('app.title')}</Header>
          <FlashAlert />
          {props.children}
          {props.back !== false && (
            <Link href={url('/login')}>{t('account.backToLogin')}</Link>
          )}
        </SpaceBetween>
      </Grid>
    </Box>
  );
}

/** The message the server left for this page (Redmine's flash). */
export function FlashAlert() {
  if (!boot.flash) return null;
  return <Alert type={boot.flash.type === 'error' ? 'error' : 'success'}>{boot.flash.text}</Alert>;
}
