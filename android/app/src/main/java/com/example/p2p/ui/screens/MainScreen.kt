package com.example.p2p.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.p2p.ui.screens.chats.ChatsScreen
import com.example.p2p.ui.screens.chats.NewChatScreen
import com.example.p2p.ui.screens.config.EngineConfigScreen
import com.example.p2p.ui.screens.conversation.ConversationScreen
import com.example.p2p.ui.screens.logs.LogsScreen
import com.example.p2p.ui.screens.profile.ProfileScreen
import com.example.p2p.ui.theme.DarkBackground
import com.example.p2p.ui.theme.DarkSurface
import com.example.p2p.viewmodel.ChatsViewModel
import com.example.p2p.viewmodel.ConversationViewModel
import com.example.p2p.viewmodel.EngineViewModel
import com.example.p2p.viewmodel.LogsViewModel
import com.example.p2p.viewmodel.NewChatViewModel
import kotlinx.coroutines.launch

sealed class DestinationScreen {
    object Main : DestinationScreen()
    object NewChat : DestinationScreen()
    data class Conversation(val conversationId: String) : DestinationScreen()
}

data class BottomNavItem(
    val title: String,
    val icon: ImageVector,
    val index: Int
)

@Composable
fun MainAppNavigation(
    engineViewModel: EngineViewModel = viewModel(),
    chatsViewModel: ChatsViewModel = viewModel(),
    newChatViewModel: NewChatViewModel = viewModel(),
    conversationViewModel: ConversationViewModel = viewModel(),
    logsViewModel: LogsViewModel = viewModel()
) {
    var currentScreen by remember { mutableStateOf<DestinationScreen>(DestinationScreen.Main) }

    BackHandler(enabled = currentScreen != DestinationScreen.Main) {
        currentScreen = DestinationScreen.Main
    }

    AnimatedContent(
        targetState = currentScreen,
        transitionSpec = { slideInVertically() togetherWith slideOutVertically() },
        label = "ScreenNavigation"
    ) { screen ->
        when (screen) {
            DestinationScreen.Main -> {
                TopLevelPagerScreen(
                    engineViewModel = engineViewModel,
                    chatsViewModel = chatsViewModel,
                    logsViewModel = logsViewModel,
                    onOpenNewChat = {
                        newChatViewModel.clearState()
                        currentScreen = DestinationScreen.NewChat
                    },
                    onOpenConversation = { convId ->
                        currentScreen = DestinationScreen.Conversation(convId)
                    }
                )
            }
            DestinationScreen.NewChat -> {
                NewChatScreen(
                    viewModel = newChatViewModel,
                    onBack = { currentScreen = DestinationScreen.Main },
                    onOpenConversation = { convId ->
                        currentScreen = DestinationScreen.Conversation(convId)
                    }
                )
            }
            is DestinationScreen.Conversation -> {
                ConversationScreen(
                    conversationId = screen.conversationId,
                    viewModel = conversationViewModel,
                    onBack = { currentScreen = DestinationScreen.Main }
                )
            }
        }
    }
}

@Composable
private fun TopLevelPagerScreen(
    engineViewModel: EngineViewModel,
    chatsViewModel: ChatsViewModel,
    logsViewModel: LogsViewModel,
    onOpenNewChat: () -> Unit,
    onOpenConversation: (String) -> Unit
) {
    val pagerState = rememberPagerState(initialPage = 0) { 4 }
    val scope = rememberCoroutineScope()

    BackHandler(enabled = pagerState.currentPage > 0) {
        scope.launch {
            pagerState.animateScrollToPage(0)
        }
    }

    val navItems = remember {
        listOf(
            BottomNavItem(title = "Engine", icon = Icons.Default.Security, index = 0),
            BottomNavItem(title = "Chats", icon = Icons.Default.ChatBubble, index = 1),
            BottomNavItem(title = "Profile", icon = Icons.Default.Person, index = 2),
            BottomNavItem(title = "Logs", icon = Icons.Default.ListAlt, index = 3)
        )
    }

    Scaffold(
        bottomBar = {
            Surface(
                color = DarkSurface,
                shape = RectangleShape,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        navItems.forEach { item ->
                            val selected = pagerState.currentPage == item.index
                            val contentColor = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer
                                        else Color.Transparent
                                    )
                                    .clickable {
                                        scope.launch {
                                            pagerState.animateScrollToPage(item.index)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(2.dp)
                                            .background(MaterialTheme.colorScheme.primary)
                                            .align(Alignment.TopCenter)
                                    )
                                }
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = item.title,
                                        tint = contentColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                        ),
                                        color = contentColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        containerColor = DarkBackground
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = paddingValues.calculateBottomPadding())
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (page) {
                    0 -> EngineConfigScreen(viewModel = engineViewModel)
                    1 -> ChatsScreen(
                        viewModel = chatsViewModel,
                        onOpenNewChat = onOpenNewChat,
                        onOpenConversation = onOpenConversation
                    )
                    2 -> ProfileScreen(
                        engineViewModel = engineViewModel,
                        chatsViewModel = chatsViewModel,
                        onOpenConversation = onOpenConversation
                    )
                    3 -> LogsScreen(viewModel = logsViewModel)
                }
            }
        }
    }
}
