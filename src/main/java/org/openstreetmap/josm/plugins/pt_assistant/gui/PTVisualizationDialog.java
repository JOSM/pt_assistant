// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.EnumMap;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSlider;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;

/**
 * Dockable JOSM toggle dialog for quickly switching PT visualization modes
 * and per-mode display options (opacity, stops, stop labels, rainbow segment style).
 */
public class PTVisualizationDialog extends ToggleDialog {
    private final Map<PTViewMode, JRadioButton> modeButtons = new EnumMap<>(PTViewMode.class);
    private final JSlider opacitySlider;
    private final JLabel opacityValueLabel;
    private final JCheckBox showStopsCheck;
    private final JCheckBox showLabelsCheck;
    private final JLabel rainbowStyleLabel;
    private final JComboBox<RainbowSegmentStyle> rainbowStyleCombo;
    private final JLabel spiderOffsetLabel;
    private final JSlider spiderOffsetSlider;
    private final JLabel spiderOffsetValueLabel;
    private final Runnable viewListener = this::syncFromProperties;
    private boolean syncing;

    public PTVisualizationDialog() {
        super(
            tr("PT Visualization"),
            "bus",
            tr("Switch PT Assistant visualization mode and display options"),
            null,
            170,
            true,
            PTAssistantPluginPreferences.class
        );

        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));

        JPanel modesPanel = new JPanel();
        modesPanel.setLayout(new BoxLayout(modesPanel, BoxLayout.Y_AXIS));
        modesPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        ButtonGroup group = new ButtonGroup();
        for (PTViewMode mode : PTViewMode.values()) {
            JRadioButton radio = new JRadioButton(tr(mode.getLabelKey()));
            radio.setAlignmentX(Component.LEFT_ALIGNMENT);
            radio.addActionListener(e -> {
                if (!syncing && radio.isSelected()) {
                    PTProperties.setPaintViewMode(mode);
                    repaintMap();
                }
            });
            group.add(radio);
            modesPanel.add(radio);
            modeButtons.put(mode, radio);
        }
        root.add(modesPanel);

        JPanel controlsPanel = new JPanel(new GridBagLayout());
        controlsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        controlsPanel.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(2, 2, 2, 2);
        gbc.anchor = GridBagConstraints.WEST;

        gbc.gridx = 0;
        gbc.gridy = 0;
        controlsPanel.add(new JLabel(tr("Opacity:")), gbc);

        opacitySlider = new JSlider(0, 100, 40);
        opacitySlider.setMajorTickSpacing(25);
        opacitySlider.setPaintTicks(true);
        opacityValueLabel = new JLabel("40%");
        opacitySlider.addChangeListener(e -> {
            int val = opacitySlider.getValue();
            opacityValueLabel.setText(val + "%");
            if (!syncing) {
                PTProperties.setModeOpacity(PTProperties.getPaintViewMode(), val);
                repaintMap();
            }
        });

        gbc.gridx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1.0;
        controlsPanel.add(opacitySlider, gbc);

        gbc.gridx = 2;
        gbc.fill = GridBagConstraints.NONE;
        gbc.weightx = 0.0;
        controlsPanel.add(opacityValueLabel, gbc);

        JPanel togglesRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        showStopsCheck = new JCheckBox(tr("Show stops"));
        showStopsCheck.addActionListener(e -> {
            if (!syncing) {
                PTProperties.setShowStops(PTProperties.getPaintViewMode(), showStopsCheck.isSelected());
                repaintMap();
            }
        });
        showLabelsCheck = new JCheckBox(tr("Show labels"));
        showLabelsCheck.addActionListener(e -> {
            if (!syncing) {
                PTProperties.setShowStopLabels(PTProperties.getPaintViewMode(), showLabelsCheck.isSelected());
                repaintMap();
            }
        });
        togglesRow.add(showStopsCheck);
        togglesRow.add(showLabelsCheck);

        gbc.gridx = 0;
        gbc.gridy = 1;
        gbc.gridwidth = 3;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        controlsPanel.add(togglesRow, gbc);

        rainbowStyleLabel = new JLabel(tr("Rainbow:"));
        rainbowStyleCombo = new JComboBox<>(RainbowSegmentStyle.values());
        rainbowStyleCombo.addActionListener(e -> {
            if (!syncing) {
                RainbowSegmentStyle selected = (RainbowSegmentStyle) rainbowStyleCombo.getSelectedItem();
                PTProperties.setRainbowSegmentStyle(selected);
                repaintMap();
            }
        });

        gbc.gridy = 2;
        gbc.gridwidth = 1;
        gbc.fill = GridBagConstraints.NONE;
        controlsPanel.add(rainbowStyleLabel, gbc);

        gbc.gridx = 1;
        gbc.gridwidth = 2;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        controlsPanel.add(rainbowStyleCombo, gbc);

        spiderOffsetLabel = new JLabel(tr("Min way length:"));
        spiderOffsetSlider = new JSlider(0, 50, PTProperties.SPIDER_MIN_WAY_LENGTH_METERS.get());
        spiderOffsetSlider.setMajorTickSpacing(10);
        spiderOffsetSlider.setPaintTicks(true);
        spiderOffsetSlider.setToolTipText(tr("Minimum way length in meters to show colored in spider diagram"));
        spiderOffsetValueLabel = new JLabel(spiderOffsetSlider.getValue() + " m");
        spiderOffsetSlider.addChangeListener(e -> {
            int val = spiderOffsetSlider.getValue();
            spiderOffsetValueLabel.setText(val + " m");
            if (!syncing) {
                PTProperties.SPIDER_MIN_WAY_LENGTH_METERS.put(val);
                repaintMap();
            }
        });

        gbc.gridx = 0;
        gbc.gridy = 3;
        gbc.gridwidth = 1;
        gbc.fill = GridBagConstraints.NONE;
        gbc.weightx = 0.0;
        controlsPanel.add(spiderOffsetLabel, gbc);

        gbc.gridx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.weightx = 1.0;
        controlsPanel.add(spiderOffsetSlider, gbc);

        gbc.gridx = 2;
        gbc.fill = GridBagConstraints.NONE;
        gbc.weightx = 0.0;
        controlsPanel.add(spiderOffsetValueLabel, gbc);

        root.add(controlsPanel);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.add(root, BorderLayout.NORTH);
        createLayout(wrapper, true, null);

        syncFromProperties();
        PTProperties.addViewChangeListener(viewListener);
    }

    final void syncFromProperties() {
        syncing = true;
        try {
            PTViewMode mode = PTProperties.getPaintViewMode();
            JRadioButton button = modeButtons.get(mode);
            if (button != null) {
                button.setSelected(true);
            }
            int opacity = PTProperties.getModeOpacity(mode);
            opacitySlider.setValue(opacity);
            opacityValueLabel.setText(opacity + "%");
            showStopsCheck.setSelected(PTProperties.isShowStops(mode));
            showLabelsCheck.setSelected(PTProperties.isShowStopLabels(mode));

            boolean isRainbow = mode == PTViewMode.RAINBOW_STOPS;
            rainbowStyleLabel.setEnabled(isRainbow);
            rainbowStyleCombo.setEnabled(isRainbow);
            rainbowStyleCombo.setSelectedItem(PTProperties.getRainbowSegmentStyle());

            boolean isSpider = mode == PTViewMode.SPIDER_BUNDLES;
            int minLength = Math.max(0, Math.min(50, PTProperties.SPIDER_MIN_WAY_LENGTH_METERS.get()));
            spiderOffsetLabel.setEnabled(isSpider);
            spiderOffsetSlider.setEnabled(isSpider);
            spiderOffsetValueLabel.setEnabled(isSpider);
            spiderOffsetSlider.setValue(minLength);
            spiderOffsetValueLabel.setText(minLength + " m");
        } finally {
            syncing = false;
        }
    }

    @Override
    public void destroy() {
        PTProperties.removeViewChangeListener(viewListener);
        super.destroy();
    }

    private static void repaintMap() {
        if (MainApplication.getMap() != null && MainApplication.getMap().mapView != null) {
            MainApplication.getMap().mapView.repaint();
        }
    }
}
