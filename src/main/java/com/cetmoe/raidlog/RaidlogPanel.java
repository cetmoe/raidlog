package com.cetmoe.raidlog;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.LinkBrowser;

class RaidlogPanel extends PluginPanel
{
	private static final Pattern TOKEN = Pattern.compile("rl_[A-Za-z0-9_-]{20,}");
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
	private static final int TEXT_WIDTH = 165;

	private final RaidlogConfig config;
	private final ConfigManager configManager;
	private final RaidUploader uploader;

	private final JPanel connectionSection = section();
	private final JPanel uploadSection = section();
	private final JPanel setupSection = section();
	private final JPasswordField tokenField = new JPasswordField();
	private final JLabel tokenError = label("", FontManager.getRunescapeSmallFont(), ColorScheme.PROGRESS_ERROR_COLOR);

	RaidlogPanel(RaidlogConfig config, ConfigManager configManager, RaidUploader uploader)
	{
		this.config = config;
		this.configManager = configManager;
		this.uploader = uploader;

		setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

		tokenField.setAlignmentX(Component.LEFT_ALIGNMENT);
		tokenField.setMaximumSize(new Dimension(Short.MAX_VALUE, 26));
		tokenField.addActionListener(e -> saveToken());
		tokenError.setVisible(false);

		add(connectionSection);
		add(uploadSection);
		add(setupSection);

		rebuild();
	}

	void refresh()
	{
		SwingUtilities.invokeLater(this::rebuild);
	}

	private void rebuild()
	{
		ConnectionStatus status = uploader.getStatus();
		buildConnection(status);
		buildUpload(uploader.getLastUpload());
		buildSetup(status);
		revalidate();
		repaint();
	}

	private void buildConnection(ConnectionStatus status)
	{
		connectionSection.removeAll();
		connectionSection.add(header("SERVER CONNECTION"), BorderLayout.NORTH);
		JPanel card = card();

		Color color;
		String title;
		String detail = status.getDetail();
		switch (status.getState())
		{
			case CONNECTED:
				color = ColorScheme.PROGRESS_COMPLETE_COLOR;
				title = "Connected";
				break;
			case CHECKING:
				color = ColorScheme.PROGRESS_INPROGRESS_COLOR;
				title = "Checking...";
				break;
			case REJECTED:
				color = ColorScheme.PROGRESS_ERROR_COLOR;
				title = "Token refused";
				break;
			case UNREACHABLE:
				color = ColorScheme.PROGRESS_ERROR_COLOR;
				title = "Not connected";
				break;
			case NOT_SET_UP:
				color = ColorScheme.MEDIUM_GRAY_COLOR;
				title = "Not set up";
				if (detail == null)
				{
					detail = "Follow the steps below.";
				}
				break;
			case OFF:
			default:
				color = ColorScheme.MEDIUM_GRAY_COLOR;
				title = "Uploads off";
				detail = "Turn on Upload raids in the Raidlog plugin settings.";
				break;
		}

		JPanel top = new JPanel(new BorderLayout());
		top.setOpaque(false);
		top.setAlignmentX(Component.LEFT_ALIGNMENT);
		JPanel state = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
		state.setOpaque(false);
		state.add(new Dot(color));
		state.add(label(title, FontManager.getRunescapeBoldFont(), status.getState() == ConnectionStatus.State.CONNECTED ? Color.WHITE : color));
		top.add(state, BorderLayout.WEST);
		if (status.getUsername() != null)
		{
			JLabel user = label(status.getUsername(), FontManager.getRunescapeFont(), ColorScheme.LIGHT_GRAY_COLOR);
			user.putClientProperty("html.disable", Boolean.TRUE);
			top.add(user, BorderLayout.EAST);
		}
		top.setMaximumSize(new Dimension(Short.MAX_VALUE, top.getPreferredSize().height));
		card.add(top);

		if (detail != null)
		{
			card.add(Box.createVerticalStrut(4));
			card.add(label(wrap(detail), FontManager.getRunescapeSmallFont(),
				color == ColorScheme.PROGRESS_ERROR_COLOR ? color : ColorScheme.LIGHT_GRAY_COLOR));
		}

		if (config.uploadEnabled() && status.getState() != ConnectionStatus.State.CHECKING)
		{
			card.add(Box.createVerticalStrut(6));
			JPanel buttons = new JPanel(new GridLayout(1, 2, 6, 0));
			buttons.setOpaque(false);
			buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
			buttons.setMaximumSize(new Dimension(Short.MAX_VALUE, 25));
			buttons.add(button("Check again", () -> uploader.checkConnection(false)));
			buttons.add(button("Open site", this::openSite));
			card.add(buttons);
		}

		connectionSection.add(card, BorderLayout.CENTER);
	}

	private void buildUpload(UploadResult last)
	{
		uploadSection.removeAll();
		uploadSection.setVisible(last != null);
		if (last == null)
		{
			return;
		}
		uploadSection.add(header("LAST UPLOAD"), BorderLayout.NORTH);
		JPanel card = card();
		JPanel top = new JPanel(new BorderLayout());
		top.setOpaque(false);
		top.setAlignmentX(Component.LEFT_ALIGNMENT);
		top.add(label(last.getRaid(), FontManager.getRunescapeBoldFont(), Color.WHITE), BorderLayout.WEST);
		top.add(label(TIME.format(last.getAt()), FontManager.getRunescapeSmallFont(), ColorScheme.LIGHT_GRAY_COLOR), BorderLayout.EAST);
		top.setMaximumSize(new Dimension(Short.MAX_VALUE, top.getPreferredSize().height));
		card.add(top);
		card.add(Box.createVerticalStrut(4));
		if (last.isLogged())
		{
			card.add(label("Logged", FontManager.getRunescapeSmallFont(), ColorScheme.PROGRESS_COMPLETE_COLOR));
		}
		else
		{
			card.add(label(wrap("Not logged: " + last.getError()), FontManager.getRunescapeSmallFont(), ColorScheme.PROGRESS_ERROR_COLOR));
		}
		uploadSection.add(card, BorderLayout.CENTER);
	}

	private void buildSetup(ConnectionStatus status)
	{
		setupSection.removeAll();
		boolean show = config.apiToken().trim().isEmpty()
			|| status.getState() == ConnectionStatus.State.NOT_SET_UP
			|| status.getState() == ConnectionStatus.State.REJECTED;
		setupSection.setVisible(show);
		if (!show)
		{
			return;
		}
		setupSection.add(header("GETTING STARTED"), BorderLayout.NORTH);
		JPanel card = card();

		step(card, "1. Log in", "Log in to your Raidlog site with Discord.");
		card.add(Box.createVerticalStrut(4));
		card.add(fullWidth(button("Open site", this::openSite)));
		card.add(Box.createVerticalStrut(8));

		step(card, "2. Create a token", "Click Plugin at the top of the site, create a token and copy it. It is only shown once.");
		card.add(Box.createVerticalStrut(8));

		step(card, "3. Paste it here", "Paste the token below and press Save.");
		card.add(Box.createVerticalStrut(4));
		card.add(tokenField);
		card.add(tokenError);
		card.add(Box.createVerticalStrut(4));
		JPanel buttons = new JPanel(new GridLayout(1, 2, 6, 0));
		buttons.setOpaque(false);
		buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
		buttons.setMaximumSize(new Dimension(Short.MAX_VALUE, 25));
		buttons.add(button("Paste", this::pasteToken));
		buttons.add(button("Save", this::saveToken));
		card.add(buttons);

		if (!config.uploadEnabled())
		{
			card.add(Box.createVerticalStrut(8));
			step(card, "4. Turn on uploads", "Turn on Upload raids in the Raidlog plugin settings.");
		}

		setupSection.add(card, BorderLayout.CENTER);
	}

	private void saveToken()
	{
		String token = new String(tokenField.getPassword()).trim();
		if (token.isEmpty())
		{
			return;
		}
		if (!TOKEN.matcher(token).matches())
		{
			tokenError.setText(wrap("That isn't a Raidlog token. It starts with rl_."));
			tokenError.setVisible(true);
			revalidate();
			return;
		}
		tokenError.setVisible(false);
		tokenField.setText("");
		if (token.equals(config.apiToken().trim()))
		{
			uploader.checkConnection(false);
		}
		else
		{
			configManager.setConfiguration(RaidlogConfig.GROUP, "apiToken", token);
		}
	}

	private void pasteToken()
	{
		try
		{
			Object text = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
			if (text != null)
			{
				tokenField.setText(text.toString().trim());
				tokenError.setVisible(false);
			}
		}
		catch (UnsupportedFlavorException | IOException | IllegalStateException e)
		{
		}
	}

	private void openSite()
	{
		String url = config.serverUrl().trim();
		if (url.startsWith("https://") || url.startsWith("http://"))
		{
			LinkBrowser.browse(url);
		}
	}

	private static JPanel section()
	{
		JPanel panel = new JPanel(new BorderLayout());
		panel.setOpaque(false);
		panel.setBorder(new EmptyBorder(0, 0, 10, 0));
		panel.setAlignmentX(Component.LEFT_ALIGNMENT);
		return panel;
	}

	private static JPanel card()
	{
		JPanel card = new JPanel();
		card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
		card.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		card.setBorder(new EmptyBorder(8, 8, 8, 8));
		return card;
	}

	private static JLabel header(String text)
	{
		JLabel header = label(text, FontManager.getRunescapeSmallFont(), ColorScheme.LIGHT_GRAY_COLOR);
		header.setBorder(new EmptyBorder(0, 2, 4, 0));
		return header;
	}

	private static void step(JPanel card, String title, String description)
	{
		card.add(label(title, FontManager.getRunescapeBoldFont(), Color.WHITE));
		JLabel text = label(wrap(description), FontManager.getRunescapeSmallFont(), ColorScheme.LIGHT_GRAY_COLOR);
		text.setBorder(new EmptyBorder(2, 0, 0, 0));
		card.add(text);
	}

	private static JLabel label(String text, Font font, Color color)
	{
		JLabel label = new JLabel(text);
		label.setFont(font);
		label.setForeground(color);
		label.setAlignmentX(Component.LEFT_ALIGNMENT);
		return label;
	}

	private static JButton button(String text, Runnable action)
	{
		JButton button = new JButton(text);
		button.setFocusPainted(false);
		button.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
		button.setBackground(ColorScheme.DARK_GRAY_COLOR);
		button.addActionListener(e -> action.run());
		return button;
	}

	private static JComponent fullWidth(JComponent component)
	{
		component.setAlignmentX(Component.LEFT_ALIGNMENT);
		component.setMaximumSize(new Dimension(Short.MAX_VALUE, 25));
		return component;
	}

	private static String wrap(String text)
	{
		String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
		return "<html><body style='width:" + TEXT_WIDTH + "px'>" + escaped + "</body></html>";
	}

	private static class Dot extends JComponent
	{
		private static final int SIZE = 8;
		private final Color color;

		Dot(Color color)
		{
			this.color = color;
			setPreferredSize(new Dimension(SIZE, SIZE));
		}

		@Override
		protected void paintComponent(Graphics g)
		{
			Graphics2D g2 = (Graphics2D) g.create();
			g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			g2.setColor(color);
			g2.fillOval(0, (getHeight() - SIZE) / 2, SIZE, SIZE);
			g2.dispose();
		}
	}
}
