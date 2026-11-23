import type { ReactElement } from 'react';

/** A card the app adds to the dashboard, after the counts; link goes to its full page. */
export interface DashboardCard {
  key: string;
  title: string;
  element: ReactElement;
  link?: string;
}

/** The app's own dashboard cards. */
export const dashboardCards: DashboardCard[] = [];
