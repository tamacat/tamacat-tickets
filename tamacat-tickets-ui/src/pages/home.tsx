import Box from '@cloudscape-design/components/box';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';

import { boot, t, url } from '../lib/boot';
import { mount } from '../lib/mount';
import { Shell } from '../shell/Shell';

/** Home: a starting point until the project and issue pages arrive (P1). */
function HomePage() {
  return (
    <Shell active="/">
      <ContentLayout header={<Header variant="h1">{t('home.welcome', { name: boot.user?.name ?? '' })}</Header>}>
        <Container header={<Header variant="h2">{t('home.start')}</Header>}>
          <SpaceBetween size="s">
            <Link href={url('/projects')}>{t('nav.projects')}</Link>
            <Link href={url('/issues')}>{t('nav.issues')}</Link>
            <Box variant="small" color="text-body-secondary">
              {t('home.version', { version: boot.version })}
            </Box>
          </SpaceBetween>
        </Container>
      </ContentLayout>
    </Shell>
  );
}

mount(<HomePage />);
