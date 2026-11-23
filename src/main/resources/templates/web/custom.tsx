import type { ReactElement } from 'react';
import type { IconName } from './icons';

/** A page beyond the CRUD ones; a label also puts it in the menu, with its icon. */
export interface CustomRoute {
  path: string;
  element: ReactElement;
  label?: string;
  icon?: IconName;
}

/** The app's own pages, routed after the CRUD ones. */
export const customRoutes: CustomRoute[] = [];
