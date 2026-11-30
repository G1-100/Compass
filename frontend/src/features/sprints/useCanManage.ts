// true when the signed-in user leads the team that owns the project. the server still checks every write.
import { useEffect, useState } from 'react';
import { projectsApi } from '../../api/projects';
import { useAuth } from '../../auth/AuthContext';

export function useCanManage(projectId: number): boolean {
  const { roleIn } = useAuth();
  const [teamId, setTeamId] = useState<number | null>(null);

  useEffect(() => {
    let active = true;
    projectsApi
      .get(projectId)
      .then((project) => {
        if (active) setTeamId(project.teamId);
      })
      .catch(() => undefined);
    return () => {
      active = false;
    };
  }, [projectId]);

  return teamId !== null && roleIn(teamId) === 'LEAD';
}
