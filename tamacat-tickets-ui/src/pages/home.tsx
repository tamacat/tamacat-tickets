import Box from '@cloudscape-design/components/box';
import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';
import Link from '@cloudscape-design/components/link';
import SpaceBetween from '@cloudscape-design/components/space-between';
import { useEffect, useState } from 'react';

import { api } from '../lib/api';
import { boot, t, url } from '../lib/boot';
import { formatTime } from '../lib/issues';
import { mount } from '../lib/mount';
import { Shell } from '../shell/Shell';

/** Home: a starting point until the project and issue pages arrive (P1). */
interface LatestNews {
  id: number;
  title: string;
  summary: string;
  author: string | null;
  createdOn: string | null;
  project: { name: string };
}

function HomePage() {
  // WelcomeController#index: News.latest (5)
  const [news, setNews] = useState<LatestNews[]>([]);
  useEffect(() => {
    api
      .get<{ items: LatestNews[] }>('/api/news?limit=5')
      .then((d) => setNews(d.items))
      .catch(() => setNews([]));
  }, []);
  return (
    <Shell active="/">
      <ContentLayout header={<Header variant="h1">{t('home.welcome', { name: boot.user?.name ?? '' })}</Header>}>
        <SpaceBetween size="l">
        <Container header={<Header variant="h2">{t('home.start')}</Header>}>
          <SpaceBetween size="s">
            <Link href={url('/projects')}>{t('nav.projects')}</Link>
            <Link href={url('/issues')}>{t('nav.issues')}</Link>
            <Box variant="small" color="text-body-secondary">
              {t('home.version', { version: boot.version })}
            </Box>
          </SpaceBetween>
        </Container>
        {news.length > 0 && (
          <Container
            header={
              <Header variant="h2" actions={<Link href={url('/news')}>{t('news.viewAll')}</Link>}>
                {t('news.latest')}
              </Header>
            }
          >
            <SpaceBetween size="s">
              {news.map((n) => (
                <SpaceBetween key={n.id} size="xxxs">
                  <Box>
                    {n.project.name}: <Link href={url(`/news/${n.id}`)}>{n.title}</Link>
                  </Box>
                  {n.summary && <Box>{n.summary}</Box>}
                  <Box variant="small" color="text-body-secondary">
                    {t('news.addedBy', { author: n.author ?? '', time: formatTime(n.createdOn) })}
                  </Box>
                </SpaceBetween>
              ))}
            </SpaceBetween>
          </Container>
        )}
        </SpaceBetween>
      </ContentLayout>
    </Shell>
  );
}

mount(<HomePage />);
