import Container from '@cloudscape-design/components/container';
import ContentLayout from '@cloudscape-design/components/content-layout';
import Header from '@cloudscape-design/components/header';

import { boot, t, url } from '../lib/boot';
import { IssueForm } from '../lib/IssueForm';
import { issuePath } from '../lib/issues';
import { mount } from '../lib/mount';
import { projectPath } from '../lib/projects';
import { Shell, useFlash } from '../shell/Shell';

/** A new issue (Redmine: /projects/{identifier}/issues/new). */
function IssueNewPage() {
  const identifier = decodeURIComponent(
    window.location.pathname.substring(boot.contextPath.length).split('/')[2] ?? '',
  );
  const [flash] = useFlash();
  const copyFrom = new URLSearchParams(window.location.search).get('copy_from') ?? undefined;
  const breadcrumbs = [
    { text: t('nav.projects'), href: '/projects' },
    { text: identifier, href: projectPath(identifier) },
    { text: t('nav.issues'), href: `${projectPath(identifier)}/issues` },
    { text: t('issue.new'), href: `${projectPath(identifier)}/issues/new` },
  ];
  return (
    <Shell active="/projects" flash={flash} breadcrumbs={breadcrumbs} contentType="form">
      <ContentLayout header={<Header variant="h1">{copyFrom ? t('issue.copy.title', { id: copyFrom }) : t('issue.new')}</Header>}>
        <Container>
          <IssueForm
            project={identifier}
            copyFrom={copyFrom}
            onSaved={(id) => (window.location.href = url(issuePath(id)))}
            onCancel={() => (window.location.href = url(`${projectPath(identifier)}/issues`))}
          />
        </Container>
      </ContentLayout>
    </Shell>
  );
}

mount(<IssueNewPage />);
