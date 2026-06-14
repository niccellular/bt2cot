
package com.atakmap.android.bt2cot.plugin;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;

import gov.tak.api.plugin.IPlugin;
import gov.tak.api.plugin.IServiceController;
import com.atakmap.android.bt2cot.bt2cotMapComponent;
import com.atakmap.coremap.log.Log;

public class bt2cotLifecycle extends AbstractPlugin implements IPlugin {

    private final static String TAG = "bt2cotLifecycle";

    public bt2cotLifecycle(IServiceController serviceController) {
        super(serviceController,
                new bt2cotTool(serviceController
                        .getService(PluginContextProvider.class)
                        .getPluginContext()),
                new bt2cotMapComponent());
        Log.d(TAG, "bt2cotLifecycle");
    }
}
