/** A screen of the app's own, in the home menu after the CRUD lists. */
export interface CustomScreen {
  href: string;
  label: string;
}

/** The app's own screens (files in app/). */
export const customScreens: CustomScreen[] = [];
