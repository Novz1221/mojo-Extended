package git.artdeell.mojo.instances;

import java.io.File;

public class DisplayInstance {
    protected transient File mInstanceRoot;
    public String name;
    public String versionId;
    public String icon;

    protected void sanitize() {
        sanitizeIcon();
    }

    protected DisplayInstance() {
    }

    /** @return a stable identifier of the instance (its directory name) */
    public String getId() {
        return mInstanceRoot == null ? "" : mInstanceRoot.getName();
    }

    /** @return folder milik instance ini (selalu folder instance, walau data game dibagi bersama) */
    public File getRootDirectory() {
        return mInstanceRoot;
    }

    protected File getInstanceIconLocation() {
        return new File(mInstanceRoot, "icon.webp");
    }

    private void sanitizeIcon() {
        if(!InstanceIconProvider.hasStaticIcon(icon)) {
            icon = InstanceIconProvider.FALLBACK_ICON_NAME;
        }
    }
}
