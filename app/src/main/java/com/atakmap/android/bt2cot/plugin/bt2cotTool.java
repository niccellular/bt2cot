
package com.atakmap.android.bt2cot.plugin;

import android.content.Context;

import com.atak.plugins.impl.AbstractPluginTool;
import gov.tak.api.util.Disposable;

public class bt2cotTool extends AbstractPluginTool implements Disposable {

    private final static String TAG = "bt2cotTool";

    public bt2cotTool(Context context) {
        super(context,
                context.getString(R.string.app_name),
                context.getString(R.string.app_name),
                context.getResources().getDrawable(R.drawable.bt2c_toolbar),
                "com.atakmap.android.bt2cot.SHOW_PLUGIN");
        PluginNativeLoader.init(context);
    }

    @Override
    public void dispose() {
    }

}
